package lab.takeaway;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.*;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnProperty(name = "takeaway.messaging.mode", havingValue = "rabbitmq")
public class BrokerConfiguration {
  @Bean
  CachingConnectionFactory brokerConnection(
      @Value("${spring.rabbitmq.host:127.0.0.1}") String host,
      @Value("${spring.rabbitmq.port:5678}") int port,
      @Value("${spring.rabbitmq.username:guest}") String username,
      @Value("${spring.rabbitmq.password:guest}") String password) {
    if (!host.equals("127.0.0.1") && !host.equals("localhost"))
      throw new IllegalStateException("local_broker_required");
    var factory = new CachingConnectionFactory(host, port);
    factory.setUsername(username);
    factory.setPassword(password);
    factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
    factory.setPublisherReturns(true);
    return factory;
  }

  @Bean
  RabbitTemplate brokerTemplate(CachingConnectionFactory factory) {
    var template = new RabbitTemplate(factory);
    template.setMandatory(true);
    return template;
  }

  @Bean
  RabbitAdmin brokerAdmin(CachingConnectionFactory factory) {
    return new RabbitAdmin(factory);
  }

  @Bean
  Declarables brokerTopology(@Value("${takeaway.messaging.namespace:takeaway.v4}") String ns) {
    if (!ns.matches("[a-zA-Z0-9.-]{3,80}"))
      throw new IllegalArgumentException("invalid_broker_namespace");
    var events = new DirectExchange(ns + ".events", true, false);
    var dead = new DirectExchange(ns + ".dead", true, false);
    var queue =
        QueueBuilder.durable(ns + ".notifications")
            .quorum()
            .withArgument("x-delivery-limit", 5)
            .deadLetterExchange(ns + ".dead")
            .deadLetterRoutingKey("poison")
            .build();
    var dlq = QueueBuilder.durable(ns + ".dead-letters").build();
    return new Declarables(
        events,
        dead,
        queue,
        dlq,
        BindingBuilder.bind(queue).to(events).with("order.event"),
        BindingBuilder.bind(dlq).to(dead).with("poison"));
  }

  @Bean
  SimpleMessageListenerContainer notificationConsumer(
      CachingConnectionFactory factory,
      BrokerOutbox bridge,
      @Value("${takeaway.messaging.namespace:takeaway.v4}") String ns) {
    var container = new SimpleMessageListenerContainer(factory);
    container.setQueueNames(ns + ".notifications");
    container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
    container.setPrefetchCount(8);
    container.setConcurrentConsumers(1);
    container.setDefaultRequeueRejected(false);
    container.setMessageListener((ChannelAwareMessageListener) bridge::receive);
    return container;
  }
}
