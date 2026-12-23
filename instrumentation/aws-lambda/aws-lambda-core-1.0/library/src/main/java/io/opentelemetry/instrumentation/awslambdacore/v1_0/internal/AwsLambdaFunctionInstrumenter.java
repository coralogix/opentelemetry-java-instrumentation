/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.instrumentation.awslambdacore.v1_0.internal;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.instrumentation.api.instrumenter.Instrumenter;
import io.opentelemetry.instrumentation.api.internal.ContextPropagationDebug;
import io.opentelemetry.instrumentation.awslambdacore.v1_0.AwsLambdaRequest;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collections;
import javax.annotation.Nullable;

/**
 * This class is internal and is hence not for public use. Its APIs are unstable and can change at
 * any time.
 */
public class AwsLambdaFunctionInstrumenter {

  private static final String AWS_TRACE_HEADER_PROP = "com.amazonaws.xray.traceheader";
  @Nullable private static final MethodHandle GET_XRAY_TRACE_ID = findGetXrayTraceId();

  private final OpenTelemetry openTelemetry;
  final Instrumenter<AwsLambdaRequest, Object> instrumenter;

  public AwsLambdaFunctionInstrumenter(
      OpenTelemetry openTelemetry, Instrumenter<AwsLambdaRequest, Object> instrumenter) {
    this.openTelemetry = openTelemetry;
    this.instrumenter = instrumenter;
  }

  public boolean shouldStart(Context parentContext, AwsLambdaRequest input) {
    return instrumenter.shouldStart(parentContext, input);
  }

  public Context start(Context parentContext, AwsLambdaRequest input) {
    return instrumenter.start(parentContext, input);
  }

  public void end(
      Context context,
      AwsLambdaRequest input,
      @Nullable Object response,
      @Nullable Throwable error) {
    instrumenter.end(context, input, response, error);
  }

  public Context extract(AwsLambdaRequest input) {
    ContextPropagationDebug.debugContextLeakIfEnabled();

    Context root = Context.root();
    TextMapPropagator propagator = openTelemetry.getPropagators().getTextMapPropagator();
    Context contextFromHeaders = propagator.extract(root, input.getHeaders(), MapGetter.INSTANCE);
    if (contextFromHeaders != root) {
      return contextFromHeaders;
    }

    com.amazonaws.services.lambda.runtime.Context awsContext = input.getAwsContext();
    if (awsContext != null
        && awsContext.getClientContext() != null
        && awsContext.getClientContext().getCustom() != null) {
      Context contextFromClient =
          propagator.extract(root, awsContext.getClientContext().getCustom(), MapGetter.INSTANCE);
      if (contextFromClient != root) {
        return contextFromClient;
      }
    }

    String xrayTraceId = getXrayTraceId(awsContext);
    if (xrayTraceId == null || xrayTraceId.isEmpty()) {
      return root;
    }
    return propagator.extract(
        root, Collections.singletonMap(AWS_TRACE_HEADER_PROP, xrayTraceId), MapGetter.INSTANCE);
  }

  @Nullable
  private static String getXrayTraceId(
      @Nullable com.amazonaws.services.lambda.runtime.Context awsContext) {
    if (awsContext == null) {
      return null;
    }
    if (GET_XRAY_TRACE_ID == null) {
      return null;
    }
    try {
      return (String) GET_XRAY_TRACE_ID.invoke(awsContext);
    } catch (Throwable ignored) {
      return null;
    }
  }

  @Nullable
  private static MethodHandle findGetXrayTraceId() {
    try {
      return MethodHandles.publicLookup()
          .findVirtual(
              com.amazonaws.services.lambda.runtime.Context.class,
              "getXrayTraceId",
              MethodType.methodType(String.class));
    } catch (NoSuchMethodException | IllegalAccessException | SecurityException ignored) {
      return null;
    }
  }
}
