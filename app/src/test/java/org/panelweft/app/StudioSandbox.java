package org.panelweft.app;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.panelweft.api.*;
import org.panelweft.core.CandidateTransactions;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.*;
import org.panelweft.generation.candidate.*;
import org.panelweft.generation.provider.*;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.persistence.Migration;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;

/** Test composition. No credential material retained, no network transport, no file outside a new sample. */
final class StudioSandbox implements GenerationModule, GenerationPort, PlatformService, CredentialStore {
    final GenerationRepository repository = new GenerationRepository();
    final AtomicInteger requests = new AtomicInteger();
    private Services services;
    ProjectTxSupport transactions;
    volatile LocalGeneration local;
    volatile ServiceSetting real;
    volatile boolean configured;

    public List<Migration> migrations() { return GenerationSchema.migrations(); }
    public CandidateParticipant participant() {
        return new CandidateParticipantImpl(repository, Clock.systemUTC(), CandidateTransactions::matchesImage);
    }
    public GenerationPort connect(Services services) {
        this.services = services;
        transactions = new ProjectTxSupport(services.transactions());
        return this;
    }
    public CompletionStage<Result<Unit>> resume(Session session) {
        if (local != null && local.session().equals(session)) return local.resume(session);
        return CompletableFuture.supplyAsync(() -> {
            var context = services.context().get();
            if (context == null || !session.equals(context.session())) return fail(Code.SESSION_INVALID);
            local = new LocalGeneration(session, context.project().directory().resolve(".generation-responses"),
                    repository, transactions, services.assets(), services.commands(), services.resources(),
                    services.candidates(), this, this, services.retainCheck(),
                    new BailianImageProvider((address, key, payload) -> {
                        requests.incrementAndGet();
                        return completedFuture(new BailianHttpResponse(200, """
                                {"request_id":"local-test","usage":{"total_tokens":26},"output":{"choices":[
                                {"message":{"content":[{"image":"https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/local.png"}]}}
                                ]}}"""));
                    }), setting -> completedFuture(ok(BailianModels.require(setting.endpoint().model()).capabilities())),
                    (url, media) -> CompletableFuture.supplyAsync(() -> {
                        try (var bytes = new ByteArrayOutputStream()) {
                            ImageIO.write(SampleProject.draw(2), "png", bytes);
                            return ok(new RawImage(Media.PNG, bytes.toByteArray()));
                        } catch (java.io.IOException error) { return fail(Code.RESOURCE_UNREADABLE); }
                    }));
            return ok(Unit.DONE);
        });
    }
    public CompletionStage<Result<Unit>> quiesce(Session s, boolean confirmed) { return local.quiesce(s, confirmed); }
    public CompletionStage<Result<TaskView>> status(Query q, TaskId task) { return local.status(q, task); }
    public CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt) {
        return local.reconcile(session, task, attempt);
    }

    public CompletionStage<Result<List<ServiceSetting>>> settings() {
        var current = real;
        return completedFuture(ok(current == null ? List.of(LocalGeneration.MOCK)
                : List.of(LocalGeneration.MOCK, current)));
    }
    public synchronized CompletionStage<Result<ServiceSetting>> configure(ServiceSetting requested) {
        if (requested.revision() != (real == null ? 0 : real.revision())
                || !BailianImageProvider.supports(requested.endpoint())) return completedFuture(fail(Code.STATE_CONFLICT));
        real = new ServiceSetting(requested.endpoint(), requested.enabled(), requested.revision() + 1);
        return completedFuture(ok(real));
    }
    public CompletionStage<Result<CredentialState>> status(Endpoint e) {
        return completedFuture(ok(configured ? CredentialState.PRESENT : CredentialState.ABSENT));
    }
    public synchronized CompletionStage<Result<Unit>> set(Endpoint e, char[] key) {
        if (real == null || !real.endpoint().equals(e)) return completedFuture(fail(Code.STATE_CONFLICT));
        configured = key.length > 0;
        real = new ServiceSetting(e, real.enabled(), real.revision() + 1);
        return completedFuture(ok(Unit.DONE));
    }
    public CompletionStage<Result<Unit>> use(Endpoint e, Consumer<char[]> callback) {
        if (!configured) return completedFuture(fail(Code.CREDENTIAL_UNAVAILABLE));
        callback.accept(new char[] { 'x' });
        return completedFuture(ok(Unit.DONE));
    }
    public CompletionStage<Result<Unit>> remove(Endpoint e) { return set(e, new char[0]); }
    public CompletionStage<Result<PlatformInfo>> capabilities() { return services.platform().capabilities(); }
    public CompletionStage<Result<Path>> exportDirectory(Session s) { return services.platform().exportDirectory(s); }
    public CompletionStage<Result<OutputTarget>> inspectOutput(Session s, Path p) {
        return services.platform().inspectOutput(s, p);
    }
    public CompletionStage<Result<Unit>> publish(Session s, Path p, OutputTarget t, boolean b) {
        return services.platform().publish(s, p, t, b);
    }
    public CompletionStage<Result<Unit>> abandon(Session s, OutputTarget t) { return services.platform().abandon(s, t); }
    public CompletionStage<Result<Unit>> reveal(Session s, Path p) { return services.platform().reveal(s, p); }
}
