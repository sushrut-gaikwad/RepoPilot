package dev.repopilot;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/** Full Spring context against a pgvector Testcontainer; no real GitHub or NVIDIA calls. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "spring.security.oauth2.client.registration.github.client-id=test-client",
        "spring.security.oauth2.client.registration.github.client-secret=test-secret",
        "repopilot.nvidia.api-key=test-key",
        "repopilot.nvidia.base-url=http://localhost:1",
        "repopilot.github.api-base-url=http://localhost:1",
        "spring.config.import=" // never read the developer's .env in tests
})
public @interface IntegrationTest {
}
