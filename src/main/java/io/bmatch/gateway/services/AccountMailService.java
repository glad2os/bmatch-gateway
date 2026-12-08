package io.bmatch.gateway.services;

import io.bmatch.gateway.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;

@Service
public class AccountMailService {

    private final OneTimeTokenService tokens;
    private final MailService mailService;
    private final String frontendUrl;

    public AccountMailService(OneTimeTokenService tokens, MailService mailService,
                              @Value("${bmatch.frontendUrl}") String frontendUrl) {
        this.tokens = tokens;
        this.mailService = mailService;
        this.frontendUrl = frontendUrl;
    }

    public Mono<Void> sendConfirmation(User user) {
        return tokens.issue("confirm", String.valueOf(user.getId()), Duration.ofDays(1))
                .flatMap(token -> mailService.send(user.getEmail(), "Confirm your BubbleMatch email",
                        "Open this link to confirm the address: " + frontendUrl + "/confirm-email?token=" + token));
    }
}
