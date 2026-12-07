package br.com.urbana.connect.interfaces.rest.briefing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ConditionalOnExpression("${urbana.payments.asaas.enabled:false} || "
        + "(${hermes.poc.enabled:false} && ${urbana.briefing.poc-fixtures-enabled:false})")
public @interface ConditionalOnCustomerBriefingEnabled {
}
