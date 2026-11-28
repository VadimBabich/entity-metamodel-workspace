package io.github.vadimbabich.workspace.config;

import io.r2dbc.spi.ConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.ReactiveTransactionManager;

@Configuration(proxyBeanMethods = false)
class TransactionConfiguration {

  @Bean
  ReactiveTransactionManager transactionManager(ConnectionFactory connectionFactory, CallerSettingsSource callers) {
    return new CallerSettingsTransactionManager(connectionFactory, callers);
  }
}
