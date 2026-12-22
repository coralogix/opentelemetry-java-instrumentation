/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.javaagent.instrumentation.awslambdaevents.v2_2;

import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.hasClassesNamed;
import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.implementsInterface;
import static io.opentelemetry.javaagent.instrumentation.awslambdaevents.v2_2.AwsLambdaSingletons.flushTimeout;
import static net.bytebuddy.matcher.ElementMatchers.isPublic;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import io.opentelemetry.context.Scope;
import io.opentelemetry.instrumentation.api.instrumenter.Instrumenter;
import io.opentelemetry.instrumentation.awslambdacore.v1_0.AwsLambdaRequest;
import io.opentelemetry.instrumentation.awslambdaevents.common.v2_2.internal.SqsProcessingSelection;
import io.opentelemetry.instrumentation.awslambdacore.v1_0.internal.MapUtils;
import io.opentelemetry.javaagent.bootstrap.OpenTelemetrySdkAccess;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.implementation.bytecode.assign.Assigner.Typing;
import net.bytebuddy.matcher.ElementMatcher;

class AwsLambdaRequestHandlerInstrumentation implements TypeInstrumentation {

  @Override
  public ElementMatcher<ClassLoader> classLoaderOptimization() {
    return hasClassesNamed("com.amazonaws.services.lambda.runtime.RequestHandler");
  }

  @Override
  public ElementMatcher<TypeDescription> typeMatcher() {
    return implementsInterface(named("com.amazonaws.services.lambda.runtime.RequestHandler"));
  }

  @Override
  public void transform(TypeTransformer transformer) {
    transformer.applyAdviceToMethod(
        isPublic()
            .and(named("handleRequest"))
            .and(takesArgument(1, named("com.amazonaws.services.lambda.runtime.Context"))),
        getClass().getName() + "$HandleRequestAdvice");
  }

  @SuppressWarnings("unused")
  public static class HandleRequestAdvice {

    @SuppressWarnings("TooManyParameters")
    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static void onEnter(
        @Advice.Argument(value = 0, typing = Typing.DYNAMIC) Object arg,
        @Advice.Argument(1) Context context,
        @Advice.Local("otelInput") AwsLambdaRequest input,
        @Advice.Local("otelTriggerInstrumentation")
            Instrumenter<AwsLambdaRequest, Object> triggerInstrumentation,
        @Advice.Local("otelTriggerContext") io.opentelemetry.context.Context triggerContext,
        @Advice.Local("otelTriggerScope") Scope triggerScope,
        @Advice.Local("otelFunctionContext") io.opentelemetry.context.Context functionContext,
        @Advice.Local("otelFunctionScope") Scope functionScope,
        @Advice.Local("otelMessageContext") io.opentelemetry.context.Context unusedMessageContext,
        @Advice.Local("otelMessageScope") Scope unusedMessageScope) {
      if (arg instanceof SQSEvent
          && SqsProcessingSelection.isSelected(
              io.opentelemetry.context.Context.current(), (SQSEvent) arg)) {
        return;
      }

      Map<String, String> headers = Collections.emptyMap();
      if (arg instanceof APIGatewayProxyRequestEvent) {
        headers = MapUtils.lowercaseMap(((APIGatewayProxyRequestEvent) arg).getHeaders());
      }
      input = AwsLambdaRequest.create(context, arg, headers);
      io.opentelemetry.context.Context upstreamContext =
          AwsLambdaSingletons.functionInstrumenter().extract(input);

      if (!AwsLambdaSingletons.functionInstrumenter().shouldStart(upstreamContext, input)) {
        return;
      }

      triggerInstrumentation = AwsLambdaSingletons.getTriggers().getInstrumenterForRequest(input);

      if (triggerInstrumentation != null) {
        triggerContext = triggerInstrumentation.start(upstreamContext, input);
      }

      io.opentelemetry.context.Context parentForFunctionContext =
          triggerContext != null ? triggerContext : upstreamContext;
      functionContext =
          AwsLambdaSingletons.functionInstrumenter().start(parentForFunctionContext, input);

      OpenTelemetrySdkAccess.sendEarlySpans(upstreamContext, triggerContext, functionContext);

      if (triggerContext != null) {
        triggerScope = triggerContext.makeCurrent();
      }

      if (arg instanceof SQSEvent) {
        functionContext = SqsProcessingSelection.select(functionContext, (SQSEvent) arg);
      }
      functionScope = functionContext.makeCurrent();
    }

    @SuppressWarnings("TooManyParameters")
    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void stopSpan(
        @Advice.Argument(value = 0, typing = Typing.DYNAMIC) Object arg,
        @Advice.Return(typing = Typing.DYNAMIC) @Nullable Object result,
        @Advice.Thrown Throwable throwable,
        @Advice.Local("otelInput") AwsLambdaRequest input,
        @Advice.Local("otelTriggerInstrumentation")
            Instrumenter<AwsLambdaRequest, Object> triggerInstrumentation,
        @Advice.Local("otelTriggerContext") io.opentelemetry.context.Context triggerContext,
        @Advice.Local("otelTriggerScope") Scope triggerScope,
        @Advice.Local("otelFunctionContext") io.opentelemetry.context.Context functionContext,
        @Advice.Local("otelFunctionScope") Scope functionScope) {

      if (functionScope != null) {
        functionScope.close();
        AwsLambdaSingletons.functionInstrumenter().end(functionContext, input, result, throwable);
      }

      if (triggerScope != null) {
        triggerScope.close();
        triggerInstrumentation.end(triggerContext, input, result, throwable);
      }

      OpenTelemetrySdkAccess.forceFlush(flushTimeout().toNanos(), TimeUnit.NANOSECONDS);
    }
  }
}
