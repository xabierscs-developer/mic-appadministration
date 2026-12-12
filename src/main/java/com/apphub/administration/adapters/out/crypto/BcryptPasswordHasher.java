package com.apphub.administration.adapters.out.crypto;

import com.apphub.administration.application.port.out.PasswordHasherPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

public class BcryptPasswordHasher implements PasswordHasherPort {
    private final BCryptPasswordEncoder encoder;

    public BcryptPasswordHasher(int strength) { this.encoder = new BCryptPasswordEncoder(strength); }

    @Override
    public String hash(String password) { return encoder.encode(password); }

    @Override
    public boolean matches(String password, String hash) { return encoder.matches(password, hash); }
}
