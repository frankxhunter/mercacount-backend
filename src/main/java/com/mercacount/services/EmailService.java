package com.mercacount.services;

import com.mercacount.models.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class EmailService {

    @Autowired
    private JavaMailSender mailSender;

    @Value("${spring.mail.username:}")
    private String fromAddress;

    public void sendEmailConfirmation(User user, String token, String baseUrlFront) {
        String confirmUrl = baseUrlFront + "/confirm-email?token=" + token;
        send(user, "Confirma tu correo en MercaCount",
                "Hola,\n\nPor favor, haz clic en el siguiente enlace para confirmar tu correo:\n"
                + confirmUrl + "\n\nSi no has solicitado esta cuenta, puedes ignorar este mensaje.");
    }

    public void sendGoogleRecovery(User user, String code) {
        send(user, "Confirma el acceso con Google a MercaCount",
                "Pega este código en la pantalla de MercaCount donde intentaste entrar con Google:\n\n"
                + code + "\n\nEl código caduca en 15 minutos. Si no pediste conectar Google, ignora el mensaje.");
    }

    private void send(User user, String subject, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setTo(user.getEmail());
        if (!fromAddress.isEmpty()) {
            message.setFrom(fromAddress);
        }
        message.setSubject(subject);
        message.setText(text);

        mailSender.send(message);
    }
}

