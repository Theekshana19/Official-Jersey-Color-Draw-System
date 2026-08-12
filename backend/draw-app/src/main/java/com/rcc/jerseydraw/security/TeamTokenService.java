package com.rcc.jerseydraw.security;

import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Issues and resolves team access tokens.
 *
 * A token is 32 bytes of {@link SecureRandom}, base64url, and is returned exactly once — at the moment
 * it is issued. Only its SHA-256 hash is persisted, so it cannot be read back out of the database or
 * recovered from a backup.
 *
 * Two properties this design gives that a batch id in a URL never could:
 *
 * - It is unguessable, so nobody can reveal on another batch's behalf by editing a number.
 * - It names its own (draw, batch) pair, so authorisation is a lookup rather than a comparison
 *   against something the caller supplied. A team endpoint resolves the token and acts on whatever
 *   batch it points at; there is no parameter for the caller to swap.
 */
@Service
public class TeamTokenService {

    private static final int TOKEN_BYTES = 32;

    private final TeamSessionRepository repository;
    private final SecureRandom secureRandom = new SecureRandom();

    public TeamTokenService(TeamSessionRepository repository) {
        this.repository = repository;
    }

    /** The plaintext token, returned to the caller once and never stored. */
    public record IssuedToken(Long drawId, Long batchId, String token) {
    }

    /**
     * Issues, or re-issues, the token for a batch in a draw.
     *
     * Re-issuing replaces the hash, which implicitly invalidates whatever link was printed before —
     * that is the recovery path when a leader's phone is lost or a link leaks.
     */
    @Transactional
    public IssuedToken issue(Long drawId, Long batchId) {
        byte[] raw = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String hash = hash(token);

        TeamSessionEntity session = repository.findByDrawIdAndBatchId(drawId, batchId)
                .orElseGet(() -> new TeamSessionEntity(drawId, batchId, hash));
        session.replaceToken(hash);
        repository.save(session);

        return new IssuedToken(drawId, batchId, token);
    }

    /**
     * Resolves a token to its session, or fails.
     *
     * The error is deliberately identical for an unknown token, a revoked one and a malformed one: a
     * caller probing tokens learns only that this one did not work.
     */
    @Transactional
    public TeamSessionEntity resolve(String token) {
        if (token == null || token.isBlank()) {
            throw unauthorised();
        }
        TeamSessionEntity session = repository.findByTokenHashAndActiveTrue(hash(token))
                .orElseThrow(TeamTokenService::unauthorised);
        session.touch();
        repository.save(session);
        return session;
    }

    private static ApiException unauthorised() {
        return ApiException.forbidden("INVALID_TOKEN", "This draw link is not recognised.");
    }

    static String hash(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable.", e);
        }
    }
}
