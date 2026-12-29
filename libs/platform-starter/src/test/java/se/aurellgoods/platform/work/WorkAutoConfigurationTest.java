package se.aurellgoods.platform.work;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.rabbitmq.autoconfigure.RabbitAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import tools.jackson.databind.json.JsonMapper;

/** Which beans a service gets, and the retry setting. Nothing here connects to RabbitMQ. */
class WorkAutoConfigurationTest {

    private final ApplicationContextRunner work = new ApplicationContextRunner()
            .withBean(JsonMapper.class, JsonMapper::new)
            .withConfiguration(AutoConfigurations.of(PlatformWorkAutoConfiguration.class));

    private final ApplicationContextRunner withRabbit = work
            .withConfiguration(AutoConfigurations.of(RabbitAutoConfiguration.class));

    @Test
    void retriesTwiceByDefaultWithAWaitQueueEach() {
        withRabbit.run(context -> {
            assertThat(context).hasSingleBean(WorkPublisher.class).hasSingleBean(WorkRunner.class);
            assertThat(context.getBean(WorkProperties.class).retryDelays())
                    .containsExactly(Duration.ofSeconds(10), Duration.ofMinutes(1));
            assertThat(queueNames(context.getBean(WorkTopology.class)))
                    .containsExactly("test.work", "test.work.retry.1", "test.work.retry.2", "test.work.dlq");
        });
    }

    @Test
    void aServiceCanSetItsOwnDelays() {
        withRabbit.withPropertyValues("platform.work.retry-delays=5s").run(context ->
                assertThat(queueNames(context.getBean(WorkTopology.class)))
                        .containsExactly("test.work", "test.work.retry.1", "test.work.dlq"));
    }

    @Test
    void refusesADelayThatIsNotPositive() {
        withRabbit.withPropertyValues("platform.work.retry-delays=10s,0s").run(context -> assertThat(context).hasFailed()
                .getFailure().rootCause().hasMessageContaining("platform.work.retry-delays"));
    }

    @Test
    void aServiceWithoutRabbitGetsNothing() {
        work.run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(WorkPublisher.class).doesNotHaveBean(WorkRunner.class));
    }

    private static List<String> queueNames(WorkTopology topology) {
        return topology.consumedQueue("test.work").stream()
                .filter(Queue.class::isInstance).map(declarable -> ((Queue) declarable).getName()).toList();
    }
}
