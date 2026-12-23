package com.releaseguard.core.aicall;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class LeakGuard {

    private static final List<Pattern> SECRETS = Stream.of(
            "sk-[A-Za-z0-9_-]{20,}", "(?i)bearer\\s+[a-z0-9._~+/-]{16,}", "eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}",
            "-----BEGIN [A-Z ]*PRIVATE KEY", "AKIA[0-9A-Z]{16}", "(?i)(password|passwd|secret|api[_-]?key|access[_-]?token)\\s*=\\s*[^\\s\"\\\\]{6,}",
            "(?i)(set-)?cookie:\\s*\\S+=").map(Pattern::compile).toList();
    private static final List<String> OWN = List.of("spring.datasource.password", "spring.data.redis.password", "releaseguard.admin.password",
            "releaseguard.evidence.secret-key", "releaseguard.ai.openai.api-key");

    private final List<String> own;

    LeakGuard(Environment settings) {
        own = OWN.stream().map(settings::getProperty).filter(v -> v != null && v.length() >= 8).toList();
    }

    public Optional<String> refuse(String prompt, String healthPath, String buildLabel) {
        if (own.stream().anyMatch(secret -> contains(prompt, secret)) || SECRETS.stream().anyMatch(p -> p.matcher(prompt).find())) {
            return Optional.of("PROMPT_HAS_SECRET");
        }
        if (healthPath != null && healthPath.length() > 1
                && Pattern.compile("(?<![A-Za-z0-9_-])" + Pattern.quote(healthPath) + "(?![A-Za-z0-9_-])", Pattern.CASE_INSENSITIVE).matcher(prompt).find()) {
            return Optional.of("PROMPT_HAS_HEALTH_PATH");
        }
        if (buildLabel != null && buildLabel.length() > 3 && !buildLabel.matches("[vV]?[0-9.]+")) {
            String extra = buildLabel.contains("+") ? buildLabel.substring(buildLabel.indexOf('+') + 1) : "";
            boolean named = Stream.concat(Stream.of(buildLabel), Stream.of(extra.split("[,+; ]"))).map(String::strip)
                    .filter(part -> part.length() > 4).anyMatch(part -> contains(prompt, part));
            if (named) {
                return Optional.of("PROMPT_HAS_BUILD_LABEL");
            }
        }
        return Optional.empty();
    }

    private static boolean contains(String prompt, String value) {
        String escaped = JsonMapper.shared().writeValueAsString(value);
        return prompt.contains(value) || prompt.contains(escaped.substring(1, escaped.length() - 1));
    }
}
