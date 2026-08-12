package com.rcc.jerseydraw.verification;

import com.rcc.draw.draw.domain.allocation.DrawAllocationEngine;
import com.rcc.draw.verification.CommitmentService;
import com.rcc.draw.verification.VerificationService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Exposes the frozen domain core as Spring beans.
 *
 * This is the only place the two worlds meet, and the direction of the dependency is the point: the
 * application knows about the core, the core knows nothing about Spring. The allocation engine has no
 * annotations, no injected collaborators and no framework on its classpath — it is constructed here
 * with its production {@code SecureRandom} and handed to the lock service as an ordinary object.
 *
 * Keeping it a plain object is also what lets the same class be exercised 100,000 times in a
 * distribution test without a Spring context.
 */
@Configuration
public class DomainCoreConfig {

    /**
     * The production engine, seeded from the OS entropy source.
     *
     * Never wire a seeded generator here. The seeded constructor exists for the core's own
     * distribution tests and would make a real draw reproducible.
     */
    @Bean
    public DrawAllocationEngine drawAllocationEngine() {
        return new DrawAllocationEngine();
    }

    @Bean
    public CommitmentService commitmentService() {
        return new CommitmentService();
    }

    @Bean
    public VerificationService verificationService() {
        return new VerificationService();
    }
}
