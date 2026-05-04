package com.ridewatcher.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessagePreparator;

import jakarta.mail.internet.MimeMessage;
import java.io.InputStream;

/**
 * Provides a no-op JavaMailSender when email is not configured.
 * This prevents Spring Boot from failing at startup with "Mail host must not be null".
 * When real SMTP credentials are provided in application.yml, Spring Boot's
 * auto-configured JavaMailSender takes precedence via @ConditionalOnMissingBean.
 */
@Slf4j
@Configuration
public class MailConfig {

    @Bean
    @ConditionalOnMissingBean(JavaMailSender.class)
    public JavaMailSender noOpMailSender() {
        log.info("[MAIL] No SMTP config found — email notifications disabled (using no-op sender)");
        return new JavaMailSender() {
            @Override public MimeMessage createMimeMessage() { return null; }
            @Override public MimeMessage createMimeMessage(InputStream stream) { return null; }
            @Override public void send(MimeMessage m) {}
            @Override public void send(MimeMessage... msgs) {}
            @Override public void send(MimeMessagePreparator p) {}
            @Override public void send(MimeMessagePreparator... ps) {}
            @Override public void send(SimpleMailMessage m) throws MailException {
                log.debug("[MAIL] No-op sender — message dropped: {}", m.getSubject());
            }
            @Override public void send(SimpleMailMessage... msgs) throws MailException {}
        };
    }
}
