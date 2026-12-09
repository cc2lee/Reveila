package com.reveila.spring.repository.jpa;

import java.util.List;

import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.User;

@Component
public class DataInitializer implements CommandLineRunner {

    private final UserRepository repo;
    private final PasswordEncoder passwordEncoder;
    private final ReveilaAuthProperties authProperties;

    public DataInitializer(
            UserRepository repo,
            PasswordEncoder passwordEncoder,
            ReveilaAuthProperties authProperties
    ) {
        this.repo = repo;
        this.passwordEncoder = passwordEncoder;
        this.authProperties = authProperties;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (!authProperties.isLocalEnabled()) {
            return;
        }
        if (repo.count() == 0) {
            String username = authProperties.getBootstrapAdminUsername();
            String password = authProperties.getBootstrapAdminPassword();
            if (username == null || username.isBlank() || password == null || password.isBlank()) {
                return;
            }

            User admin = new User();
            admin.setUsername(username.trim());
            admin.setPassword(passwordEncoder.encode(password));
            admin.setAuthProvider(User.PROVIDER_LOCAL);
            admin.setDisplayName("Administrator");
            admin.setRoles(List.of("ROLE_ADMIN"));
            admin.setEnabled(true);

            repo.save(admin);
        }
    }
}
