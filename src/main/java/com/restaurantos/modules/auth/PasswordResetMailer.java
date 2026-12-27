package com.restaurantos.modules.auth;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Sends reset links away from the request thread, so timing does not reveal whether an account exists. */
@Component
public class PasswordResetMailer {
    private static final Logger log = LoggerFactory.getLogger(PasswordResetMailer.class);
    private final JavaMailSender mail;
    private final boolean enabled;
    private final String from;
    private final String linkOrigin;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(200), task -> {
            Thread thread = new Thread(task, "password-reset-mail");
            thread.setDaemon(true);
            return thread;
        });

    public PasswordResetMailer(ObjectProvider<JavaMailSender> mail,
            @Value("${restaurantos.password-reset.email-enabled:false}") boolean enabled,
            @Value("${restaurantos.password-reset.email-from:}") String from,
            @Value("${restaurantos.password-reset.link-origin:}") String linkOrigin,
            @Value("${restaurantos.tenant-base-domain:orvilo.byraju.in}") String baseDomain) {
        this.mail = mail.getIfAvailable();
        this.enabled = enabled;
        this.from = from.trim();
        this.linkOrigin = (linkOrigin.isBlank() ? "https://" + baseDomain.trim() : linkOrigin.trim()).replaceFirst("/+$", "");
        if (enabled && !available())
            log.error("Password reset email is enabled but SPRING_MAIL_HOST or PASSWORD_RESET_EMAIL_FROM is missing");
    }

    public boolean available() {
        return enabled && mail != null && !from.isBlank();
    }

    public void submit(Runnable task) {
        try {
            worker.execute(task);
        } catch (RejectedExecutionException full) {
            log.warn("Security event action=PASSWORD_RESET_EMAIL_DROPPED reason=QUEUE_FULL");
        }
    }

    public void send(String recipient, String token, long validMinutes) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(recipient);
        message.setSubject("Reset your Orvilo password");
        // The fragment is never sent to a web server, so the token stays out of access logs.
        message.setText("Hello,\n\nSomeone asked to reset the password for this Orvilo account. "
            + "To choose a new password, open this link within " + validMinutes + " minutes:\n\n"
            + linkOrigin + "/reset-password#" + token
            + "\n\nIf this was not you, ignore this email. Your password has not changed.\n\nOrvilo");
        mail.send(message);
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }
}
