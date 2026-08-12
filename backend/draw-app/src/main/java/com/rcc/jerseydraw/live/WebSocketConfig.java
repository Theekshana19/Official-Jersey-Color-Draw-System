package com.rcc.jerseydraw.live;

import jakarta.servlet.ServletContext;
import jakarta.websocket.server.ServerContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;

/**
 * Registers the live endpoint at {@code /ws/draw/{drawCode}}.
 *
 * Origins are restricted to the same list the REST CORS policy uses. WebSocket handshakes are not subject to
 * CORS in the browser, so without this a page on any origin could open a socket — which for a read-only
 * public stream is a small thing, but there is no reason to allow it.
 *
 * No SockJS fallback. Every browser the leaders will use supports WebSocket, and the fallback transports bring
 * their own failure modes plus a client library the phones would have to download.
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private static final Logger log = LoggerFactory.getLogger(WebSocketConfig.class);

    private final DrawEventWebSocketHandler handler;
    private final LiveSubscriptionHandshakeGuard handshakeGuard;
    private final String[] allowedOrigins;

    public WebSocketConfig(DrawEventWebSocketHandler handler,
                           LiveSubscriptionHandshakeGuard handshakeGuard,
                           @Value("${rcc.cors.allowed-origins}") String allowedOrigins) {
        this.handler = handler;
        this.handshakeGuard = handshakeGuard;
        this.allowedOrigins = allowedOrigins.split(",");
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Two paths, one handler: a single round, or the whole ceremony. See DrawEventWebSocketHandler.
        //
        // The guard runs during the upgrade so a subscription to a code that does not exist fails as an HTTP
        // 404 rather than as a socket that opens and is then closed — which stalled clients badly enough to
        // turn one test into an eleven-minute wait.
        registry.addHandler(handler, "/ws/draw/*", "/ws/event/*")
                .setAllowedOrigins(allowedOrigins)
                .addInterceptors(new HttpSessionHandshakeInterceptor(), handshakeGuard);
    }

    /**
     * Raises the frame size and idle timeout on the servlet container's WebSocket implementation.
     *
     * The idle timeout is generous on purpose: a leader's phone can sit quiet for a long stretch between
     * their own spin and the end of the ceremony, and the client's own 20-second ping is what actually keeps
     * the socket alive through a venue's NAT.
     *
     * Spring's {@code ServletServerContainerFactoryBean} does this in three lines, but it throws when the
     * servlet context has no {@code ServerContainer} — which is every MockMvc test in this module, so that
     * bean took the whole REST suite's application context down with it. Looking the container up and
     * skipping quietly when there is none keeps a WebSocket tuning detail from deciding whether unrelated
     * tests can start.
     */
    @Bean
    public LiveSocketLimits liveSocketLimits(ServletContext servletContext) {
        return new LiveSocketLimits(servletContext);
    }

    static final class LiveSocketLimits {

        private static final int MAX_TEXT_FRAME_BYTES = 32 * 1024;
        private static final long SESSION_IDLE_TIMEOUT_MS = 120_000L;

        LiveSocketLimits(ServletContext servletContext) {
            Object container = servletContext.getAttribute(ServerContainer.class.getName());
            if (container instanceof ServerContainer serverContainer) {
                serverContainer.setDefaultMaxTextMessageBufferSize(MAX_TEXT_FRAME_BYTES);
                serverContainer.setDefaultMaxSessionIdleTimeout(SESSION_IDLE_TIMEOUT_MS);
                log.info("Live socket limits applied: {} byte frames, {} ms idle timeout",
                        MAX_TEXT_FRAME_BYTES, SESSION_IDLE_TIMEOUT_MS);
            } else {
                log.debug("No servlet WebSocket container present; live socket limits left at defaults.");
            }
        }
    }
}
