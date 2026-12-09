package com.reveila.spring.system;

import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.security.ReveilaUserPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

/**
 * REST endpoints for local user management (solo/self-hosted accounts) and
 * Reveila role administration for both local and SSO-provisioned shadow users.
 */
@RestController
public class UserManagementController {

    private final UserService userService;

    public UserManagementController(UserService userService) {
        this.userService = userService;
    }

    public record UserSummary(
            UUID id,
            String username,
            String authProvider,
            String issuer,
            String email,
            String displayName,
            boolean enabled,
            Set<String> roles,
            UUID orgId,
            String s3FolderId
    ) {
        public static UserSummary from(User user) {
            return new UserSummary(
                    user.getId(),
                    user.getUsername(),
                    user.getAuthProvider(),
                    user.getIssuer(),
                    user.getEmail(),
                    user.getDisplayName(),
                    user.isEnabled(),
                    Set.copyOf(user.getRoles()),
                    user.getOrg() != null ? user.getOrg().getId() : null,
                    user.getS3FolderId()
            );
        }
    }

    public record CreateUserRequest(
            String username,
            String password,
            String email,
            String displayName,
            Set<String> roles,
            String s3FolderId
    ) {
    }

    public record UpdateRolesRequest(Set<String> roles) {
    }

    public record UpdatePasswordRequest(String password) {
    }

    public record UpdateEnabledRequest(boolean enabled) {
    }

    @GetMapping("/api/users/me")
    public ResponseEntity<Object> currentUser(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Object principal = auth.getPrincipal();
        if (principal instanceof User u) {
            return ResponseEntity.ok(UserSummary.from(u));
        }
        if (principal instanceof ReveilaUserPrincipal rp && rp.getReveilaUser() != null) {
            return ResponseEntity.ok(UserSummary.from(rp.getReveilaUser()));
        }
        List<String> roles = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList();
        return ResponseEntity.ok(Map.of(
                "username", auth.getName(),
                "authProvider", "SYSTEM",
                "roles", roles
        ));
    }

    @GetMapping("/api/admin/users")
    @PreAuthorize("hasRole('ADMIN')")
    public List<UserSummary> listUsers() {
        return userService.listUsers().stream().map(UserSummary::from).toList();
    }

    @GetMapping("/api/admin/users/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<UserSummary> getUser(@PathVariable UUID id) {
        return userService.getUserById(id)
                .map(u -> ResponseEntity.ok(UserSummary.from(u)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/api/admin/users")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Object> createUser(@RequestBody CreateUserRequest req) {
        try {
            User created = userService.createLocalUser(
                    req.username(),
                    req.password(),
                    req.email(),
                    req.displayName(),
                    req.roles(),
                    null,
                    req.s3FolderId()
            );
            return ResponseEntity.status(HttpStatus.CREATED).body(UserSummary.from(created));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/api/admin/users/{id}/roles")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Object> updateRoles(@PathVariable UUID id, @RequestBody UpdateRolesRequest req) {
        try {
            User updated = userService.updateRoles(id, req.roles());
            return ResponseEntity.ok(UserSummary.from(updated));
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/api/admin/users/{id}/password")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Object> updatePassword(@PathVariable UUID id, @RequestBody UpdatePasswordRequest req) {
        try {
            User updated = userService.updatePassword(id, req.password());
            return ResponseEntity.ok(UserSummary.from(updated));
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/api/admin/users/{id}/enabled")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Object> updateEnabled(@PathVariable UUID id, @RequestBody UpdateEnabledRequest req) {
        try {
            User updated = userService.setEnabled(id, req.enabled());
            return ResponseEntity.ok(UserSummary.from(updated));
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @DeleteMapping("/api/admin/users/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> deleteUser(@PathVariable UUID id) {
        try {
            userService.deleteUser(id);
            return ResponseEntity.noContent().build();
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }
}
