package org.example.projectCom.unit.service.tockenService;

import org.example.projectCom.webSocket.token.model.AgentToken;
import org.example.projectCom.webSocket.token.repository.AgentTokenRepository;
import org.example.projectCom.webSocket.token.AgentTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AgentTokenServiceTest {

    private static final String USER = "alex";

    @Mock
    private AgentTokenRepository repo;

    private AgentTokenService service;

    @BeforeEach
    void setUp() {
        service = new AgentTokenService(repo);
    }

    // ---------- issue ----------

    @Test
    @DisplayName("issue: сохраняет токен с username и возвращает его")
    void issueSavesAndReturnsToken() {
        String token = service.issue(USER);

        ArgumentCaptor<AgentToken> captor = ArgumentCaptor.forClass(AgentToken.class);
        verify(repo, times(1)).save(captor.capture());

        AgentToken saved = captor.getValue();
        assertEquals(token, saved.getToken());
        assertEquals(USER, saved.getUsername());
        assertNotNull(saved.getExpiresAt());
    }

    @Test
    @DisplayName("issue: срок жизни токена — около 24 часов (допуск 1 минута)")
    void issueSetsExpiryIn24Hours() {
        Instant before = Instant.now();

        service.issue(USER);

        Instant after = Instant.now();
        ArgumentCaptor<AgentToken> captor = ArgumentCaptor.forClass(AgentToken.class);
        verify(repo).save(captor.capture());

        Instant expiresAt = captor.getValue().getExpiresAt();
        // теперь + 24 часа, с допуском на время между замерами
        assertTrue(expiresAt.isAfter(before.plus(Duration.ofHours(24).minusMinutes(1))));
        assertTrue(expiresAt.isBefore(after.plus(Duration.ofHours(24).plusMinutes(1))));
    }

    @Test
    @DisplayName("issue: токен — 32 шестнадцатеричных символа, без дефисов")
    void issueGeneratesProperTokenFormat() {
        String token = service.issue(USER);

        assertEquals(32, token.length());
        assertTrue(token.matches("[0-9a-f]{32}"),
                "токен должен быть hex без дефисов, фактическое значение: " + token);
    }

    @Test
    @DisplayName("issue: два вызова дают разные токены")
    void issueGeneratesDifferentTokens() {
        String first = service.issue(USER);
        String second = service.issue(USER);

        assertNotEquals(first, second);
    }

    // ---------- validate ----------

    @Test
    @DisplayName("validate: токен найден и не истёк — возвращается имя пользователя")
    void validateReturnsUsername() {
        when(repo.findByTokenAndExpiresAtAfter(eq("abc123"), any(Instant.class)))
                .thenReturn(Optional.of(token("abc123", USER)));

        Optional<String> result = service.validate("abc123");

        assertTrue(result.isPresent());
        assertEquals(USER, result.get());
    }

    @Test
    @DisplayName("validate: токен не найден или истёк — пусто")
    void validateUnknownOrExpiredReturnsEmpty() {
        when(repo.findByTokenAndExpiresAtAfter(eq("abc123"), any(Instant.class)))
                .thenReturn(Optional.empty());

        assertTrue(service.validate("abc123").isEmpty());
    }

    @Test
    @DisplayName("validate: репозиторию передаётся текущий момент, а не случайное время")
    void validateUsesCurrentInstant() {
        Instant before = Instant.now();
        when(repo.findByTokenAndExpiresAtAfter(eq("abc123"), any(Instant.class)))
                .thenReturn(Optional.empty());

        service.validate("abc123");

        Instant after = Instant.now();
        ArgumentCaptor<Instant> timeCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(repo).findByTokenAndExpiresAtAfter(eq("abc123"), timeCaptor.capture());
        // переданный момент лежит между замерами — значит, это именно Instant.now()
        assertFalse(timeCaptor.getValue().isBefore(before));
        assertFalse(timeCaptor.getValue().isAfter(after));
    }

    private AgentToken token(String token, String username) {
        AgentToken t = new AgentToken();
        t.setToken(token);
        t.setUsername(username);
        t.setExpiresAt(Instant.now().plus(Duration.ofHours(1)));
        return t;
    }
}
