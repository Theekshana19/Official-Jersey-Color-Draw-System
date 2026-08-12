package com.rcc.jerseydraw.support;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Integration tests run against a real SQL Server instance, never an in-memory substitute.
 *
 * The whole claim of Phase 3 is that the database enforces the draw's integrity — unique indexes on
 * allocations, immutability triggers, pessimistic row locks, and a DATETIME2(3) column whose precision
 * the published commitment depends on. H2 would exercise none of those, so a green suite against it
 * would prove nothing about the system that actually runs the ceremony.
 *
 * Deliberately no {@code @Transactional}: several of these tests need work genuinely committed, either
 * to observe it from another thread or to prove it survived a restart. Isolation comes from
 * {@link TestDatabase} resetting the schema instead of from a rolled-back transaction.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public @interface IntegrationTest {
}
