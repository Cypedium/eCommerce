package se.aurellgoods.platform.testapp;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** A minimal service that uses the starter the way real services will. */
@SpringBootApplication
public class TestApplication {

    public record NewItem(@NotBlank String name, @Min(1) int quantity) {
    }

    @RestController
    static class TestController {

        @GetMapping("/test/me")
        Map<String, Object> me(Authentication authentication) {
            return Map.of(
                    "name", authentication.getName(),
                    "authorities", authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList());
        }

        /** Whether the request runs on a virtual thread (PlatformDefaults). */
        @GetMapping("/test/thread")
        Map<String, Boolean> thread() {
            return Map.of("virtual", Thread.currentThread().isVirtual());
        }

        @GetMapping("/test/admin")
        @PreAuthorize("hasRole('admin')")
        List<String> adminOnly() {
            return List.of("ok");
        }

        @PostMapping("/test/items")
        @ResponseStatus(HttpStatus.CREATED)
        NewItem create(@Valid @RequestBody NewItem item) {
            return item;
        }

        /** Listed in platform.security.public-paths by PlatformStarterTest. */
        @PostMapping("/test/public/hook")
        String hook() {
            return "received";
        }

        @GetMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("database password is hunter2");
        }
    }
}
