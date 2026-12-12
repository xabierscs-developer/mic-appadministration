package com.apphub.administration.adapters.out.notification;

import com.apphub.administration.application.port.out.NotifierPort;
import com.apphub.administration.domain.Models;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/** Notificador por correo mediante el SMTP global (spring.mail.*). Opcional: solo existe si hay JavaMailSender. */
public class EmailNotifier implements NotifierPort {
    private final JavaMailSender sender;
    private final String defaultFrom;

    public EmailNotifier(JavaMailSender sender, String defaultFrom) {
        this.sender = sender;
        this.defaultFrom = defaultFrom;
    }

    @Override
    public boolean supports(String type) { return "email".equals(type); }

    @Override
    public Models.NotificationResult send(Models.NotificationChannel channel, Models.NotificationMessage message) {
        try {
            MimeMessage mime = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, false, "UTF-8");
            helper.setTo(channel.config().get("to").toString());
            helper.setFrom(channel.config().get("from") instanceof String from && !from.isBlank() ? from : defaultFrom);
            helper.setSubject(message.title());
            helper.setText(message.body());
            sender.send(mime);
            return new Models.NotificationResult(true, "Enviado");
        } catch (Exception error) {
            return new Models.NotificationResult(false, "No se pudo enviar el correo.");
        }
    }
}
