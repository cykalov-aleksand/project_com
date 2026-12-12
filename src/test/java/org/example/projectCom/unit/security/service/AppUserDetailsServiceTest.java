package org.example.projectCom.unit.security.service;


import org.example.projectCom.security.model.AppUser;
import org.example.projectCom.security.repository.AppUserRepository;
import org.example.projectCom.security.service.AppUserDetailsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AppUserDetailsServiceTest {

    private static final String USERNAME = "admin";

    @Mock
    AppUserRepository repo;

    private AppUserDetailsService service;

    @BeforeEach
    void setUp() {
        service = new AppUserDetailsService(repo);
    }

    private static AppUser user(String username, String password, String role) {
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setPassword(password);
        user.setRole(role);
        return user;
    }

    @Test
    @DisplayName("пользователь найден — UserDetails собран из сущности")
    void buildsUserDetailsFromEntity() {
        when(repo.findByUsername(USERNAME))
                .thenReturn(Optional.of(user(USERNAME, "$2a$10$hash...", "ADMIN")));

        UserDetails details = service.loadUserByUsername(USERNAME);

        assertThat(details.getUsername()).isEqualTo(USERNAME);
        assertThat(details.getPassword()).isEqualTo("$2a$10$hash...");
        assertThat(details.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_ADMIN"); // builder сам добавил префикс
    }

    @Test
    @DisplayName("пользователя нет — UsernameNotFoundException с именем в тексте")
    void throwsWhenUserMissing() {
        when(repo.findByUsername(USERNAME)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.loadUserByUsername(USERNAME))
                .isInstanceOf(UsernameNotFoundException.class)
                .hasMessageContaining(USERNAME);
    }
}
