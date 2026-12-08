package io.bmatch.gateway.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Sends account mail. Without SPRING_MAIL_HOST there is no JavaMailSender: the message is logged
 * so local development still yields working links.
 */
@Service
public class MailService {

    private static final Logger log = LoggerFactory.getLogger(MailService.class);

    private final ObjectProvider<JavaMailSender> sender;
    private final String from;
    private final boolean configured;

    public MailService(ObjectProvider<JavaMailSender> sender,
                       @Value("${bmatch.mailFrom:no-reply@bubblematch.io}") String from,
                       @Value("${spring.mail.host:}") String host) {
        this.sender = sender;
        this.from = from;
        this.configured = !host.isBlank();
    }

    public Mono<Void> send(String to, String subject, String text) {
        JavaMailSender mailSender = configured ? sender.getIfAvailable() : null;
        if (mailSender == null) {
            log.info("Mail not configured, message for {}: {} — {}", to, subject, text);
            return Mono.empty();
        }
        return Mono.fromRunnable(() -> {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(to);
            message.setSubject(subject);
            message.setText(text);
            mailSender.send(message);
        }).subscribeOn(Schedulers.boundedElastic()).then();
    }
}
