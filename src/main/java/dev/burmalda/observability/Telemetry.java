package dev.burmalda.observability;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Owns SDK lifecycle and safe scopes; queue context is an ordinary W3C traceparent string. */
public final class Telemetry implements AutoCloseable {
    private static final String SERVICE = "burmalda";
    private static final ContextKey<Map<String, Object>> FIELDS = ContextKey.named("burmalda.event.fields");
    private static final TextMapGetter<Map<String, String>> GETTER = (carrier, key) -> carrier == null ? null : carrier.get(key);
    private final Tracer tracer;
    private final EventLog log;
    private final SdkTracerProvider sdk;

    public Telemetry(Tracer tracer, EventLog log) { this(tracer, log, null); }

    private Telemetry(Tracer tracer, EventLog log, SdkTracerProvider sdk) {
        this.tracer = tracer;
        this.log = log;
        this.sdk = sdk;
    }

    public static Telemetry noop() { return new Telemetry(OpenTelemetry.noop().getTracer(SERVICE), EventLog.disabled()); }

    public static Telemetry fromEnvironment(Map<String, String> environment) {
        var log = new EventLog(Path.of(environment.getOrDefault("BURMALDA_LOG_DIR", "./logs")),
                EventLog.Level.valueOf(environment.getOrDefault("BURMALDA_LOG_LEVEL", "INFO")), Clock.systemUTC());
        if (Boolean.parseBoolean(environment.getOrDefault("OTEL_SDK_DISABLED", "false"))) {
            return new Telemetry(OpenTelemetry.noop().getTracer(SERVICE), log);
        }
        String base = environment.getOrDefault("OTEL_EXPORTER_OTLP_ENDPOINT", "");
        if (base.isBlank()) base = "http://127.0.0.1:4318";
        final URI uri;
        try { uri = URI.create(base); }
        catch (IllegalArgumentException ignored) { throw new IllegalArgumentException("Invalid OTEL_EXPORTER_OTLP_ENDPOINT URL"); }
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("OTEL_EXPORTER_OTLP_ENDPOINT must be an HTTP(S) URL without credentials or query parameters");
        }
        int end = base.length();
        while (end > 0 && base.charAt(end - 1) == '/') end--;
        var exporter = OtlpHttpSpanExporter.builder().setEndpoint(base.substring(0, end) + "/v1/traces")
                .setTimeout(Duration.ofSeconds(2)).build();
        var provider = SdkTracerProvider.builder().setResource(Resource.getDefault().merge(Resource.create(
                        Attributes.of(AttributeKey.stringKey("service.name"), environment.getOrDefault("OTEL_SERVICE_NAME", SERVICE)))))
                .addSpanProcessor(BatchSpanProcessor.builder(exporter).setScheduleDelay(Duration.ofMillis(500))
                        .setExporterTimeout(Duration.ofSeconds(3)).setMaxQueueSize(2048).build()).build();
        return new Telemetry(provider.get(SERVICE), log, provider);
    }

    public Operation operation(String name) { return operation(name, Map.of()); }

    public Operation operation(String name, Map<String, ?> fields) {
        var context = Context.current();
        return new Operation(name, tracer.spanBuilder(name).setParent(context).startSpan(), context, fields);
    }

    public Operation resume(String name, String parent, Map<String, ?> fields) {
        var context = parent(parent);
        return new Operation(name, tracer.spanBuilder(name).setParent(context).startSpan(), context, fields);
    }

    public Operation linked(String name, String link, Map<String, ?> fields) {
        var builder = tracer.spanBuilder(name).setNoParent();
        var linked = Span.fromContext(parent(link)).getSpanContext();
        if (linked.isValid()) builder.addLink(linked);
        return new Operation(name, builder.startSpan(), Context.root(), fields);
    }

    public void event(EventLog.Level level, String name, Map<String, ?> fields) {
        var values = new LinkedHashMap<String, Object>();
        var inherited = Context.current().get(FIELDS);
        if (inherited != null) values.putAll(inherited);
        values.putAll(fields);
        var context = Span.current().getSpanContext();
        if (context.isValid()) {
            values.put("trace_id", context.getTraceId());
            values.put("span_id", context.getSpanId());
        }
        log.write(level, name, values);
    }

    public static String currentParent() {
        var carrier = new HashMap<String, String>();
        W3CTraceContextPropagator.getInstance().inject(Context.current(), carrier, (values, key, value) -> {
            if (values != null) values.put(key, value);
        });
        return carrier.getOrDefault("traceparent", "");
    }

    private static Context parent(String carrier) {
        return W3CTraceContextPropagator.getInstance().extract(Context.root(),
                Map.of("traceparent", carrier == null ? "" : carrier), GETTER);
    }

    @Override public void close() {
        if (sdk != null) {
            try { sdk.close(); }
            catch (RuntimeException failure) { event(EventLog.Level.WARN, "telemetry.close.failed", Map.of("error_type", failure.getClass().getSimpleName())); }
        }
    }

    public final class Operation implements AutoCloseable {
        private final String name;
        private final Span span;
        private final Scope scope;
        private final Map<String, Object> fields = new LinkedHashMap<>();
        private final long started = System.nanoTime();
        private String outcome = "succeeded";

        private Operation(String name, Span span, Context parent, Map<String, ?> initial) {
            this.name = name;
            this.span = span;
            var inherited = parent.get(FIELDS);
            if (inherited != null) fields.putAll(inherited);
            initial.forEach(this::attribute);
            scope = parent.with(span).with(FIELDS, fields).makeCurrent();
            event(EventLog.Level.INFO, name + ".started", fields);
        }

        public void attribute(String key, Object value) {
            if (!EventLog.allowed(key)) return;
            fields.put(key, value);
            if (value instanceof Number number) span.setAttribute(key, number.longValue());
            else span.setAttribute(key, value.toString());
        }

        public void failed(Throwable failure) {
            outcome = "failed";
            span.setStatus(StatusCode.ERROR, "operation_failed");
            attribute("error_type", failure == null ? "OperationFailure" : failure.getClass().getSimpleName());
        }

        public void cancelled() { outcome = "cancelled"; }

        @Override public void close() {
            attribute("duration_ms", (System.nanoTime() - started) / 1_000_000);
            attribute("outcome", outcome);
            event("failed".equals(outcome) ? EventLog.Level.ERROR : EventLog.Level.INFO, name + ".finished", fields);
            scope.close();
            span.end();
        }
    }
}
