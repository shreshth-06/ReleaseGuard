package com.releaseguard.core.generation;

import com.releaseguard.core.ai.GenerationPromptAssembler;
import com.releaseguard.core.ai.GenerationPromptInput;
import com.releaseguard.core.ai.GenerationPromptInput.Criterion;
import com.releaseguard.core.ai.GenerationPromptInput.Element;
import com.releaseguard.core.ai.LlmFailure;
import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.aicall.AiCalls;
import com.releaseguard.core.aicall.AiCalls.Stop;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.discovery.DiscoveredElement;
import com.releaseguard.core.discovery.ElementCatalog;
import com.releaseguard.core.environment.EnvironmentService;
import com.releaseguard.core.environment.EnvironmentService.Target;
import com.releaseguard.core.generation.Jobs.Task;
import com.releaseguard.core.requirement.Requirements;
import com.releaseguard.core.testcase.Content;
import com.releaseguard.core.workspace.People;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class GenerationRunner {

    private static final Logger log = LoggerFactory.getLogger(GenerationRunner.class);
    private static final int AT_ONCE = 2;

    private final Jobs jobs;
    private final GenerationService service;
    private final Requirements requirements;
    private final ElementCatalog elements;
    private final EnvironmentService environments;
    private final People people;
    private final AnswerReader reader;
    private final AiCalls calls;
    private final LlmGateway ai;
    private final ExecutorService threads = Executors.newFixedThreadPool(AT_ONCE, Thread.ofPlatform().name("generation-", 1).factory());
    private final Semaphore free = new Semaphore(AT_ONCE);

    GenerationRunner(Jobs jobs, GenerationService service, Requirements requirements, ElementCatalog elements, EnvironmentService environments,
                     People people, AnswerReader reader, AiCalls calls, LlmGateway ai) {
        this.jobs = jobs;
        this.service = service;
        this.requirements = requirements;
        this.elements = elements;
        this.environments = environments;
        this.people = people;
        this.reader = reader;
        this.calls = calls;
        this.ai = ai;
    }

    @PreDestroy
    void stop() {
        threads.shutdownNow();
    }

    @Scheduled(fixedDelayString = "PT1S")
    void poll() {
        int ended = jobs.endOverdue();
        if (ended > 0) {
            log.warn("{} generation jobs ended: they were not finished in time", ended);
        }
        while (free.tryAcquire()) {
            Task task = null;
            try {
                task = jobs.take(ai, calls.longest()).orElse(null);
                if (task == null) {
                    return;
                }
                Task taken = task;
                threads.execute(() -> {
                    try {
                        run(taken);
                    } finally {
                        free.release();
                    }
                });
            } finally {
                if (task == null) {
                    free.release();
                }
            }
        }
    }

    private void run(Task task) {
        MDC.put(CorrelationIdFilter.KEY, task.correlationId().toString());
        try {
            generate(task);
        } catch (Stop e) {
            end(task, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            end(task, "INTERRUPTED");
        } catch (RuntimeException e) {
            log.error("Generation {} failed", task.id(), e);
            end(task, e instanceof ApiException refused ? refused.code() : "INTERNAL_ERROR");
        } finally {
            MDC.remove(CorrelationIdFilter.KEY);
        }
    }

    private void end(Task task, String code) {
        jobs.finish(task.id(), "FAILED", code, List.of());
        log.warn("Generation {} failed: {}", task.id(), code);
    }

    private void generate(Task task) throws Stop, InterruptedException {
        if (!people.isActiveMember(task.workspaceId(), task.requestedBy())) {
            throw new Stop("REQUESTER_REMOVED");
        }
        var requirement = requirements.get(task.requester(), task.requirementId());
        if (requirement.revision() != task.requirementVersion()) {
            throw new Stop("REQUIREMENT_CHANGED");
        }
        var snapshot = elements.snapshot(task.requester(), task.snapshotId()).orElseThrow();
        Target target = environments.target(task.requester(), snapshot.environmentId());
        var job = new AiCalls.Job("GENERATE_TESTS", task.workspaceId(), task.id(), null, task.correlationId(), GenerationPromptAssembler.VERSION);
        var tests = calls.ask(job, describe(task, requirement, target), target.healthPath(), elements.buildLabel(task.snapshotId()).orElse(null),
                new AiCalls.Use<GenerationPromptInput, List<Content>>() {
                    @Override
                    public boolean wanted() {
                        return jobs.running(task.id());
                    }

                    @Override
                    public String render(GenerationPromptInput input) {
                        return GenerationPromptAssembler.render(input);
                    }

                    @Override
                    public LlmGateway.Answer send(GenerationPromptInput input) throws LlmFailure {
                        return ai.generateTests(input);
                    }

                    @Override
                    public AiCalls.Read<List<Content>> read(String answer) {
                        return reader.read(answer, task.requirementId(), task.requirementVersion(), task.snapshotId());
                    }

                    @Override
                    public GenerationPromptInput repair(GenerationPromptInput input, List<String> problems) {
                        return GenerationPromptAssembler.repair(input, problems);
                    }
                });
        tests.ifPresent(list -> service.save(task, list));
    }

    private GenerationPromptInput describe(Task task, Requirements.Current requirement, Target target) {
        var found = elements.verified(task.snapshotId()).stream().filter(e -> target.allowsPage(e.route())).toList();
        int[] count = service.range(task);
        return GenerationPromptAssembler.assemble(requirement.title(), requirement.description(),
                requirements.criteria(requirement.versionId()).stream().map(c -> new Criterion(c.key(), c.description())).toList(),
                task.focus(), count[0], count[1], task.guidance(), found.stream().map(DiscoveredElement::route).distinct().toList(),
                target.refs().keySet().stream().sorted().toList(),
                found.stream().map(e -> new Element(e.key(), e.route(), e.stateKey(), e.role(), e.name(), e.text())).toList());
    }
}
