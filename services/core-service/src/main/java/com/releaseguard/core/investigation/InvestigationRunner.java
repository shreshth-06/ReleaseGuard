package com.releaseguard.core.investigation;

import com.releaseguard.core.ai.InvestigationPromptAssembler;
import com.releaseguard.core.ai.InvestigationPromptInput;
import com.releaseguard.core.ai.LlmFailure;
import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.aicall.AiCalls;
import com.releaseguard.core.aicall.AiCalls.Stop;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.investigation.Investigations.Task;
import com.releaseguard.core.run.FailedResults;
import com.releaseguard.core.workspace.People;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
class InvestigationRunner {

    private static final Logger log = LoggerFactory.getLogger(InvestigationRunner.class);

    private final Investigations investigations;
    private final InvestigationService service;
    private final FailedResults results;
    private final EvidenceList evidence;
    private final AnalysisReader reader;
    private final AiCalls calls;
    private final LlmGateway ai;
    private final People people;
    private final ExecutorService thread = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("investigation").factory());
    private final AtomicBoolean busy = new AtomicBoolean();

    InvestigationRunner(Investigations investigations, InvestigationService service, FailedResults results, EvidenceList evidence, AnalysisReader reader, AiCalls calls, LlmGateway ai, People people) {
        this.investigations = investigations;
        this.service = service;
        this.results = results;
        this.evidence = evidence;
        this.reader = reader;
        this.calls = calls;
        this.ai = ai;
        this.people = people;
    }

    @PreDestroy
    void stop() {
        thread.shutdownNow();
    }

    @Scheduled(fixedDelayString = "PT1S")
    void poll() {
        int ended = investigations.endOverdue();
        if (ended > 0) {
            log.warn("{} investigations ended: they were not finished in time", ended);
        }
        investigations.classified();
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        boolean started = false;
        try {
            var task = investigations.take(ai, calls.longest());
            if (task.isPresent()) {
                thread.execute(() -> {
                    try {
                        run(task.get());
                    } finally {
                        busy.set(false);
                    }
                });
                started = true;
            }
        } finally {
            if (!started) {
                busy.set(false);
            }
        }
    }

    private void run(Task task) {
        MDC.put(CorrelationIdFilter.KEY, task.correlationId().toString());
        CurrentUser requester = new CurrentUser(task.requestedBy(), "", "", false, task.workspaceId(), Role.VIEWER);
        try {
            investigate(requester, task);
        } catch (Stop e) {
            end(requester, task, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            end(requester, task, "INTERRUPTED");
        } catch (RuntimeException e) {
            log.error("Investigation {} failed", task.id(), e);
            end(requester, task, "INTERNAL_ERROR");
        } finally {
            MDC.remove(CorrelationIdFilter.KEY);
        }
    }

    private void end(CurrentUser requester, Task task, String code) {
        service.finish(requester, task, null, code);
        log.warn("Investigation {} failed: {}", task.id(), code);
    }

    private void investigate(CurrentUser requester, Task task) throws Stop, InterruptedException {
        if (!people.isActiveMember(task.workspaceId(), task.requestedBy())) {
            throw new Stop("REQUESTER_REMOVED");
        }
        var result = results.find(task.workspaceId(), task.resultId()).orElseThrow();
        List<Item> items = evidence.collect(task.workspaceId(), result);
        investigations.evidence(task.id(), items);
        var input = InvestigationPromptAssembler.assemble(items.stream().map(i -> new InvestigationPromptInput.Evidence(i.id(), i.kind(), i.source(), i.text())).toList());
        var job = new AiCalls.Job("INVESTIGATE_FAILURE", task.workspaceId(), null, task.id(), task.correlationId(), InvestigationPromptAssembler.VERSION);
        var analysis = calls.ask(job, input, result.healthPath(), result.buildLabel(), new AiCalls.Use<InvestigationPromptInput, JsonNode>() {
            @Override
            public boolean wanted() {
                return investigations.running(task.id());
            }

            @Override
            public String render(InvestigationPromptInput input) {
                return InvestigationPromptAssembler.render(input);
            }

            @Override
            public LlmGateway.Answer send(InvestigationPromptInput input) throws LlmFailure {
                return ai.investigate(input);
            }

            @Override
            public AiCalls.Read<JsonNode> read(String answer) {
                return reader.read(answer, items);
            }

            @Override
            public InvestigationPromptInput repair(InvestigationPromptInput input, List<String> problems) {
                return InvestigationPromptAssembler.repair(input, problems);
            }
        });
        analysis.ifPresent(a -> service.finish(requester, task, a, null));
    }
}
