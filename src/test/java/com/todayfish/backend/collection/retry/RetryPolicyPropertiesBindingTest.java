package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RetryPolicyPropertiesBindingTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RetryPolicyProperties.class)
    static class TestConfig {
    }

    private ApplicationContextRunner withPolicy(int maxAttempts) {
        return contextRunner.withPropertyValues(
                "collection.retry.policies.at-v1.max-attempts="
                        + maxAttempts,
                "collection.retry.policies.at-v1.initial-delay=30s",
                "collection.retry.policies.at-v1.max-delay=5m",
                "collection.retry.policies.at-v1.lease-duration=60s"
        );
    }

    @Test
    void 정상적인_재시도_정책을_바인딩한다() {
        withPolicy(3).run(context -> {
            assertThat(context).hasNotFailed();
            RetryPolicyProperties properties =
                    context.getBean(RetryPolicyProperties.class);
            RetryPolicy policy = properties.getPolicy("at-v1");
            assertAll(
                    () -> assertEquals(3, policy.maxAttempts()),
                    () -> assertEquals(Duration.ofSeconds(30), policy.initialDelay()),
                    () -> assertEquals(Duration.ofMinutes(5), policy.maxDelay()),
                    () -> assertEquals(Duration.ofSeconds(60), policy.leaseDuration())
            );
        });
    }

    @Test
    void 설정_파일의_두_정책을_모두_바인딩한다() {
        contextRunner.withInitializer(context -> {
            try {
                new YamlPropertySourceLoader()
                        .load("application.yaml", new ClassPathResource("application.yaml"))
                        .forEach(context.getEnvironment().getPropertySources()::addLast);
            } catch (java.io.IOException exception) {
                throw new IllegalStateException("application.yaml을 읽을 수 없습니다", exception);
            }
        }).run(context -> {
            assertThat(context).hasNotFailed();
            RetryPolicyProperties properties = context.getBean(RetryPolicyProperties.class);

            assertAll(
                    () -> assertEquals(2, properties.policies().size()),
                    () -> assertEquals(3, properties.getPolicy("at-v1").maxAttempts()),
                    () -> assertEquals(Duration.ofSeconds(30), properties.getPolicy("at-v1").initialDelay()),
                    () -> assertEquals(Duration.ofMinutes(5), properties.getPolicy("at-v1").maxDelay()),
                    () -> assertEquals(Duration.ofSeconds(60), properties.getPolicy("at-v1").leaseDuration()),
                    () -> assertEquals(3, properties.getPolicy("kmi-v1").maxAttempts()),
                    () -> assertEquals(Duration.ofSeconds(30), properties.getPolicy("kmi-v1").initialDelay()),
                    () -> assertEquals(Duration.ofMinutes(5), properties.getPolicy("kmi-v1").maxDelay()),
                    () -> assertEquals(Duration.ofSeconds(60), properties.getPolicy("kmi-v1").leaseDuration())
            );
        });
    }

    @Test
    void 잘못된_재시도_정책이면_Context_시작에_실패한다() {
        withPolicy(0).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalArgumentException.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"initial-delay", "max-delay", "lease-duration"})
    void 필수_시간_설정이_누락되면_Context_시작에_실패한다(String omittedField) {
        String prefix = "collection.retry.policies.at-v1.";
        String[] fields = {"initial-delay", "max-delay", "lease-duration"};
        String[] values = {"30s", "5m", "60s"};
        java.util.List<String> properties = new java.util.ArrayList<>();
        properties.add(prefix + "max-attempts=3");

        for (int index = 0; index < fields.length; index++) {
            if (!fields[index].equals(omittedField)) {
                properties.add(prefix + fields[index] + "=" + values[index]);
            }
        }

        contextRunner.withPropertyValues(properties.toArray(String[]::new)).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(NullPointerException.class);
        });
    }

    @Test
    void 시간_설정의_형식이_잘못되면_Context_시작에_실패한다() {
        withPolicy(3)
                .withPropertyValues("collection.retry.policies.at-v1.initial-delay=invalid-duration")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void 최초_대기_시간이_최대_대기_시간보다_길면_Context_시작에_실패한다() {
        withPolicy(3)
                .withPropertyValues("collection.retry.policies.at-v1.initial-delay=6m")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalArgumentException.class);
                });
    }
}
