package com.releaseguard.core.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty("releaseguard.recover-administrator")
class RecoveryCommand implements ApplicationRunner {

    private final AdministratorRecovery recovery;
    private final ConfigurableApplicationContext context;
    private final String email;

    RecoveryCommand(AdministratorRecovery recovery, ConfigurableApplicationContext context,
                    @Value("${releaseguard.recover-administrator}") String email) {
        this.recovery = recovery;
        this.context = context;
        this.email = email;
    }

    @Override
    public void run(ApplicationArguments args) {
        int status = 0;
        try {
            System.out.println("RECOVERY temporary password: " + recovery.recover(email));
        } catch (IllegalArgumentException e) {
            System.out.println("RECOVERY refused: " + e.getMessage());
            status = 3;
        }
        int code = status;
        System.exit(SpringApplication.exit(context, () -> code));
    }
}
