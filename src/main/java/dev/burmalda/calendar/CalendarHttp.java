package dev.burmalda.calendar;

import java.io.IOException;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.*;

/** A deadline covers the entire response, including a stalled body; each response is limited to 1 MiB. */
final class CalendarHttp {
    private CalendarHttp() {}

    static HttpResponse<byte[]> send(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
        var response = client.sendAsync(request, ignored -> boundedBody());
        try { return response.get(request.timeout().orElseThrow().toMillis(), TimeUnit.MILLISECONDS); }
        catch (TimeoutException expired) { throw new HttpTimeoutException("Calendar response deadline exceeded"); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) throw io;
            throw new IOException("Invalid calendar response");
        } finally { if (!response.isDone()) response.cancel(true); }
    }

    private static HttpResponse.BodySubscriber<byte[]> boundedBody() {
        var body = HttpResponse.BodySubscribers.ofByteArray();
        return new HttpResponse.BodySubscriber<>() {
            private Flow.Subscription subscription;
            private long received;
            public CompletionStage<byte[]> getBody() { return body.getBody(); }
            public void onSubscribe(Flow.Subscription value) { subscription = value; body.onSubscribe(value); }
            public void onNext(List<ByteBuffer> buffers) {
                for (var buffer : buffers) received += buffer.remaining();
                if (received > 1_048_576) {
                    subscription.cancel(); body.onError(new IOException("Calendar response exceeds 1 MiB"));
                } else body.onNext(buffers);
            }
            public void onError(Throwable error) { body.onError(error); }
            public void onComplete() { body.onComplete(); }
        };
    }
}
