package io.prsentinel.review;

import io.prsentinel.config.SentinelProperties;
import io.prsentinel.github.GitHubException;
import io.prsentinel.scan.GitCheckout;
import io.prsentinel.webhook.JobQueue;
import io.prsentinel.webhook.ScanJob;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/** Boucle du worker : réserve une tâche, la traite, la termine ou la replanifie. */
public class ReviewWorker implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ReviewWorker.class);
    /** Délai laissé à la revue en cours à l'arrêt avant interruption (le bail est alors rendu). */
    static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(25);

    private final JobQueue queue;
    private final ReviewPipeline pipeline;
    private final ReviewStore store;
    private final SentinelProperties props;
    private volatile boolean running;
    private Thread thread;

    public ReviewWorker(JobQueue queue, ReviewPipeline pipeline, ReviewStore store, SentinelProperties props) {
        this.queue = queue;
        this.pipeline = pipeline;
        this.store = store;
        this.props = props;
    }

    /** Traite au plus une tâche ; {@code false} si la file était vide. */
    public boolean runOnce() {
        for (ScanJob lost : queue.reapExpired()) { // worker arrêté en pleine analyse, essais épuisés
            pipeline.abandon(lost, "L'analyse a été interrompue plusieurs fois."); // check conclu juste après
        }
        store.reapStale(props.queue().lease());
        // Avant les analyses : la personne qui vient d'écarter une alerte attend que le check change.
        if (pipeline.settleNextCheck()) {
            return true;
        }
        Optional<ScanJob> claimed = queue.claim(props.queue().lease());
        if (claimed.isEmpty()) {
            return false;
        }
        ScanJob job = claimed.get();
        log.info("tâche {} : {}#{} @ {} (tentative {}/{})", job.id(), job.repoFullName(), job.prNumber(),
                job.headSha().substring(0, 12), job.attempts(), job.maxAttempts());
        try {
            pipeline.process(job);
            if (!queue.complete(job)) {
                log.warn("tâche {} : bail perdu avant la fin", job.id());
            }
            pipeline.settleCheck(job);
        } catch (ReviewPipeline.LeaseLostException e) {
            log.warn("tâche {} : bail repris par un autre worker, rien publié", job.id());
        } catch (InterruptedException e) {
            // Le drapeau d'interruption ferait échouer l'écriture JDBC : on l'efface, on rend la tâche, on le remet.
            Thread.interrupted();
            fail(job, e, false);
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            boolean permanent = e instanceof GitHubException g && g.isPermanent();
            if (e instanceof GitHubException g && g.isUnauthorized()) {
                pipeline.github().invalidateToken(job.installationId(), job.repoFullName());
            }
            fail(job, e, permanent);
        }
        return true;
    }

    private void fail(ScanJob job, Exception e, boolean permanent) {
        Optional<String> status = queue.fail(job, e.getClass().getSimpleName() + ": " + e.getMessage(),
                props.queue().backoffBase(), props.queue().backoffMax(), permanent);
        log.warn("tâche {} en échec ({}) → {}", job.id(), e.getMessage(), status.orElse("bail perdu"));
        if (status.filter("dead"::equals).isPresent()) {
            pipeline.abandon(job, publicReason(e));
            pipeline.settleCheck(job);
        }
    }

    /** Cause affichée sur la PR : une catégorie, jamais le message technique (chemins, réponses d'API). */
    static String publicReason(Exception e) {
        return switch (e) {
            case ReviewPipeline.AllScannersFailedException x -> "Aucun scanner n'a pu terminer.";
            case GitCheckout.CheckoutException x -> "Le commit n'a pas pu être récupéré.";
            case GitHubException x -> "GitHub a refusé une étape de la revue.";
            default -> "Une erreur interne a interrompu la revue.";
        };
    }

    private void loop() {
        while (running && !Thread.currentThread().isInterrupted()) {
            boolean worked;
            try {
                worked = runOnce();
            } catch (VirtualMachineError e) {
                log.error("erreur fatale de la JVM dans le worker", e);
                throw e;
            } catch (Throwable e) { // le worker ne doit jamais mourir en silence
                log.error("erreur de la boucle du worker", e);
                worked = false;
            }
            if (!worked) {
                try {
                    Thread.sleep(props.queue().pollInterval());
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    @Override
    public void start() {
        int recovered = queue.recoverIgnoredRequests();
        if (recovered > 0) {
            log.info("{} analyse(s) redemandée(s) pendant le déploiement : remises en file", recovered);
        }
        running = true;
        thread = Thread.ofVirtual().name("review-worker").start(this::loop);
    }

    /** Laisse un court délai à la revue en cours, puis l'interrompt : la tâche est rendue à la file. */
    @Override
    public void stop() {
        running = false;
        if (thread != null) {
            try {
                thread.join(SHUTDOWN_GRACE);
                if (thread.isAlive()) {
                    thread.interrupt();
                    thread.join(Duration.ofSeconds(5));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running && thread != null && thread.isAlive();
    }
}
