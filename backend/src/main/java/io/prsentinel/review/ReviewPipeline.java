package io.prsentinel.review;

import io.prsentinel.billing.QuotaPolicy;
import io.prsentinel.notify.ReviewNotifier;
import io.prsentinel.agent.UsageMeter;
import io.prsentinel.config.SentinelProperties;
import io.prsentinel.diff.FindingFilter;
import io.prsentinel.diff.PullRequestDiff;
import io.prsentinel.github.GitHubAppClient;
import io.prsentinel.github.GitHubException;
import io.prsentinel.scan.Finding;
import io.prsentinel.scan.GitCheckout;
import io.prsentinel.scan.ScanResult;
import io.prsentinel.scan.Scanner;
import io.prsentinel.webhook.CheckLedger;
import io.prsentinel.webhook.JobQueue;
import io.prsentinel.webhook.ScanJob;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Revue d'une PR : diff, clone, scanners, filtre sur les lignes modifiées, triage, publication. */
public class ReviewPipeline {

    private static final Logger log = LoggerFactory.getLogger(ReviewPipeline.class);

    /** Tous les scanners ont échoué : l'infrastructure est en cause, on réessaie. */
    public static class AllScannersFailedException extends RuntimeException {
        public AllScannersFailedException(String message) {
            super(message);
        }
    }

    /** Étape de triage et de publication (agent IA, ou alertes brutes). */
    public interface Publisher {
        PublishOutcome publish(ReviewContext context);
    }

    /** Le bail a été repris par un autre worker : on ne publie rien et on n'écrit plus sur la tâche. */
    public static class LeaseLostException extends RuntimeException {
        public LeaseLostException(long jobId) {
            super("bail perdu pour la tâche " + jobId);
        }
    }

    /** Ce que voit l'étape de publication ; {@code source} n'existe que pendant l'appel. */
    public record ReviewContext(ScanJob job, String token, long reviewId, Path source, PullRequestDiff diff,
            List<ScanResult> results, List<ReviewStore.StoredFinding> findings, UsageMeter meter,
            Runnable ensureLeaseOwner, Notes notes) {}

    /** Alerte écartée par une personne, avec son motif. */
    public record Dismissed(ReviewStore.StoredFinding finding, ReviewStore.HumanException exception) {}

    /**
     * Contexte de publication.
     *
     * @param preexisting dépendances vulnérables déjà présentes sur la branche cible
     * @param lang langue des textes publiés
     * @param previous dernière revue publiée de la PR, ou {@code null}
     */
    public record Notes(int ignoredByConfig, int preexisting, List<Dismissed> dismissed, RepoConfig.Blocking blocking,
            Lang lang, ReviewStore.PreviousReview previous, String detailsUrl) {}

    /** @param news au moins un problème qui n'était pas dans la revue précédente (seul cas où l'on notifie) */
    public record PublishOutcome(long tokensIn, long tokensOut, BigDecimal costUsd, boolean blocking, boolean news) {}

    private final SentinelProperties props;
    private final JobQueue queue;
    private final ReviewStore store;
    private final GitHubAppClient github;
    private final GitCheckout checkout;
    private final List<Scanner> scanners;
    private final Publisher publisher;
    private final QuotaPolicy quota;
    private final String billingUrl;
    private final ReviewNotifier notifier;
    private final String consoleUrl;
    private final CheckLedger ledger;
    private final CheckSettler settler;

    static final String NOT_CHECKED = "Analyse impossible : cette PR n'a pas été vérifiée";
    static final String HOW_TO_RETRY =
            "{0} Relancez l'analyse avec le bouton « Re-run » de ce check, ou poussez un nouveau commit.";

    public ReviewPipeline(SentinelProperties props, JobQueue queue, ReviewStore store, GitHubAppClient github,
            GitCheckout checkout, List<Scanner> scanners, Publisher publisher) {
        this(props, queue, store, github, checkout, scanners, publisher, QuotaPolicy.UNLIMITED, null);
    }

    /** @param billingUrl page de facturation citée quand le quota est atteint ({@code null} : pas de lien) */
    public ReviewPipeline(SentinelProperties props, JobQueue queue, ReviewStore store, GitHubAppClient github,
            GitCheckout checkout, List<Scanner> scanners, Publisher publisher, QuotaPolicy quota, String billingUrl) {
        this(props, queue, store, github, checkout, scanners, publisher, quota, billingUrl, ReviewNotifier.NONE, null);
    }

    /**
     * @param notifier alertes Slack après publication (jamais bloquantes pour la revue)
     * @param consoleUrl adresse de la console, pour le lien « Details » du check ({@code null} : pas de lien)
     */
    public ReviewPipeline(SentinelProperties props, JobQueue queue, ReviewStore store, GitHubAppClient github,
            GitCheckout checkout, List<Scanner> scanners, Publisher publisher, QuotaPolicy quota, String billingUrl,
            ReviewNotifier notifier, String consoleUrl) {
        this.props = props;
        this.queue = queue;
        this.store = store;
        this.github = github;
        this.checkout = checkout;
        this.scanners = List.copyOf(scanners);
        this.publisher = publisher;
        this.quota = quota;
        this.billingUrl = billingUrl;
        this.notifier = notifier;
        this.consoleUrl = consoleUrl;
        this.ledger = store.checks();
        this.settler = new CheckSettler(ledger, store, github, props.github().checkName(), consoleUrl, billingUrl);
    }

    public GitHubAppClient github() {
        return github;
    }

    public void process(ScanJob job) throws IOException, InterruptedException {
        if (queue.hasNewerJob(job)) {
            log.info("tâche {} dépassée par un push plus récent : ignorée", job.id());
            return;
        }
        if (store.alreadyPublished(job.repoFullName(), job.prNumber(), job.headSha(),
                job.forced() ? job.receivedAt() : null)) {
            log.info("tâche {} : revue déjà publiée pour ce commit, rien à refaire", job.id());
            ledger.oweIfShared(job.installationId(), job.repoFullName(), job.headSha(), job.prNumber()); // PR rouverte
            return;
        }
        // Dès maintenant, ce commit doit un check. Il sera conclu quand plus aucune analyse ne le concernera, quoi qu'il
        // arrive d'ici là (échec, arrêt du worker, push plus récent) : voir CheckSettler.
        ledger.owe(job);
        QuotaPolicy.Quota q = quota.check(job.installationId());
        if (!q.allowed()) {
            skipOverQuota(job, q);
            return;
        }
        ensureLeaseOwner(job);
        String token = github.installationToken(job.installationId(), job.repoFullName());
        RepoConfig config = repoConfig(token, job);
        openCheck(job, token, config.lang());
        analyse(job, token, config);
    }

    /** Conclut le check de cette tâche, si plus aucune analyse ne concerne son commit. */
    public void settleCheck(ScanJob job) {
        settler.settle(job.repoFullName(), job.headSha());
    }

    /**
     * Conclut un check dû : décision humaine, échéance passée, PR fermée, ou conclusion que GitHub avait refusée. Ni
     * clone, ni scan, ni modèle.
     *
     * @return {@code false} s'il n'y en avait aucun
     */
    public boolean settleNextCheck() {
        ledger.oweForExpired();
        return settler.settleNext();
    }

    /** Check visible sur la PR dès le début ; son absence n'empêche jamais l'analyse. */
    private void openCheck(ScanJob job, String token, Lang lang) {
        if (ledger.openRun(job).isPresent()) {
            return; // nouvel essai, ou autre PR sur ce commit : on reprend le même
        }
        try {
            ledger.attach(job, github.startCheckRun(token, job.repoFullName(), props.github().checkName(), job.headSha(),
                    lang.t("Analyse de sécurité en cours"), lang.t("Semgrep, Gitleaks et Trivy, puis triage des alertes.")),
                    lang.name());
        } catch (GitHubException e) {
            log.warn("tâche {} : check « en cours » non créé ({})", job.id(), e.getMessage());
        }
    }

    /**
     * La tâche a épuisé ses essais. Sans cette étape la PR n'afficherait rien, et l'absence d'alerte passerait pour un
     * feu vert : l'échec est enregistré comme une revue, que le check et la console montrent.
     */
    public void abandon(ScanJob job, String reason) {
        ledger.owe(job);
        if (store.alreadyPublished(job.repoFullName(), job.prNumber(), job.headSha(), job.receivedAt())) {
            return; // arrêté juste après la publication : la revue existe, il ne manque que le check
        }
        RepoConfig config = RepoConfig.EMPTY;
        try {
            config = repoConfig(github.installationToken(job.installationId(), job.repoFullName()), job);
        } catch (GitHubException e) {
            log.warn("tâche {} : abandon enregistré sans les réglages du dépôt ({})", job.id(), e.getMessage());
            if (e.isPermanent()) { // app désinstallée, dépôt supprimé : il n'y a plus personne à prévenir
                return;
            }
        }
        long reviewId = store.startReview(job.installationId(), job.repoFullName(), job.prNumber(), job.headSha());
        store.finish(reviewId, "ECHEC", 0, 0, BigDecimal.ZERO, false, reason);
        store.recordPublished(reviewId, NOT_CHECKED, false, 0, config.blocking(), config.lang(),
                config.lang().t(HOW_TO_RETRY, config.lang().t(reason)));
    }

    private void analyse(ScanJob job, String token, RepoConfig config) throws IOException, InterruptedException {
        PullRequestDiff diff = github.pullRequestDiff(token, job.repoFullName(), job.prNumber());
        String cloneUrl = props.github().gitUrl().replaceAll("/+$", "") + "/" + job.repoFullName() + ".git";

        Path tmp = Files.createTempDirectory("pr-sentinel-");
        try {
            Path source = checkout.checkout(cloneUrl, job.headSha(), tmp.resolve("src"), token);
            Path reports = Files.createDirectory(tmp.resolve("reports"));
            List<ScanResult> raw = scanners.stream().map(s -> runScanner(s, source, reports)).toList();
            if (!raw.isEmpty() && raw.stream().noneMatch(ScanResult::isOk)) {
                throw new AllScannersFailedException(String.join("; ",
                        raw.stream().map(r -> r.tool() + ": " + r.error()).toList()));
            }
            List<ScanResult> changed = raw.stream()
                    .map(r -> r.withFindings(FindingFilter.keepChanged(r.findings(), diff))).toList();
            List<ScanResult> allowed = changed.stream().map(r -> r.withFindings(config.keep(r.findings()))).toList();
            List<ScanResult> introduced = withoutBaseDependencies(job, token, cloneUrl, tmp, allowed);
            int ignored = total(changed) - total(allowed);
            int preexisting = total(allowed) - total(introduced);

            Map<String, ReviewStore.HumanException> exceptions = store.activeExceptions(job.repoFullName());
            List<Finding> kept = introduced.stream().flatMap(r -> r.findings().stream()).toList();
            var prints = new Fingerprints(source);
            List<String> contexts = kept.stream().map(prints::context).collect(Collectors.toCollection(ArrayList::new));
            log.info("tâche {} : {} alerte(s) sur les lignes modifiées (sur {}), {} ignorée(s) par {}, {} déjà sur la base",
                    job.id(), kept.size(), total(raw), ignored, RepoConfig.FILE, preexisting);

            if (queue.hasNewerJob(job) || queue.rerunRequested(job)) {
                log.info("tâche {} dépassée pendant le scan : pas de publication", job.id());
                return;
            }
            ensureLeaseOwner(job);
            UsageMeter meter = new UsageMeter(props.agent());
            long reviewId = store.startReview(job.installationId(), job.repoFullName(), job.prNumber(), job.headSha());
            PublishOutcome outcome;
            try {
                List<ReviewStore.StoredFinding> stored = store.saveFindings(reviewId, kept,
                        kept.stream().map(prints::excerpt).toList(), contexts);
                List<ReviewStore.StoredFinding> open = new ArrayList<>();
                List<Dismissed> dismissed = new ArrayList<>();
                for (int i = 0; i < stored.size(); i++) {
                    var exception = exceptions.get(contexts.get(i));
                    if (exception == null) {
                        open.add(stored.get(i));
                    } else {
                        dismissed.add(new Dismissed(stored.get(i), exception));
                    }
                }
                store.markDismissed(dismissed.stream().map(d -> d.finding().id()).toList());
                List<Finding> stillOpen = open.stream().map(ReviewStore.StoredFinding::finding).toList();
                List<ScanResult> results = introduced.stream()
                        .map(r -> r.withFindings(r.findings().stream().filter(stillOpen::contains).toList())).toList();
                String fresh = github.installationToken(job.installationId(), job.repoFullName());
                Notes notes = new Notes(ignored, preexisting, dismissed, config.blocking(), config.lang(),
                        store.previousReview(job.repoFullName(), job.prNumber(), reviewId).orElse(null),
                        consoleUrl == null ? null : consoleUrl + "/console/revues/" + reviewId);
                outcome = publisher.publish(new ReviewContext(job, fresh, reviewId, source, diff, results, open, meter,
                        () -> ensureLeaseOwner(job), notes));
            } catch (RuntimeException e) {
                // Coût réel enregistré même en cas d'échec : le plafond quotidien reste juste.
                store.finish(reviewId, "ECHEC", meter.tokensIn(), meter.tokensOut(), meter.cost(), false,
                        e.getClass().getSimpleName());
                throw e;
            }
            // Hors du try : une erreur de comptabilité ne doit pas faire republier une revue déjà publiée.
            try {
                store.finish(reviewId, "TERMINEE", outcome.tokensIn(), outcome.tokensOut(), outcome.costUsd(),
                        outcome.blocking(), null);
            } catch (RuntimeException e) {
                log.error("revue {} publiée mais non clôturée en base", reviewId, e);
            }
            if (outcome.news()) {
                notifier.published(reviewId); // n'échoue jamais : une alerte manquée ne refait pas la revue
            }
        } finally {
            deleteRecursively(tmp); // dossier de travail supprimé après chaque revue
        }
    }

    private static int total(List<ScanResult> results) {
        return results.stream().mapToInt(r -> r.findings().size()).sum();
    }

    /**
     * Retire les dépendances vulnérables que la branche cible contient déjà : modifier une ligne de {@code pom.xml} ne
     * rend pas l'auteur responsable de toutes les CVE du projet. La branche cible n'est clonée que s'il y a de
     * telles alertes. En cas d'échec, tout est gardé (prudence).
     */
    private List<ScanResult> withoutBaseDependencies(ScanJob job, String token, String cloneUrl, Path tmp,
            List<ScanResult> results) throws InterruptedException {
        List<Scanner> comparable = scanners.stream().filter(Scanner::comparesWithBase).filter(s -> results.stream()
                .anyMatch(r -> r.tool().equals(s.name()) && r.findings().stream().anyMatch(f -> f.line() == null)))
                .toList();
        if (comparable.isEmpty() || job.baseSha() == null || !job.baseSha().matches("[0-9a-f]{40}")) {
            return results;
        }
        ensureLeaseOwner(job); // étape supplémentaire : le bail repart pour toute sa durée
        Map<String, Set<Finding>> known = new HashMap<>();
        try {
            Path base = checkout.checkout(cloneUrl, job.baseSha(), tmp.resolve("base"), token);
            Path reports = Files.createDirectory(tmp.resolve("reports-base"));
            for (Scanner s : comparable) {
                known.put(s.name(), Set.copyOf(new HashSet<>(runScanner(s, base, reports).findings())));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("tâche {} : branche cible non comparée ({}) : toutes les dépendances sont gardées", job.id(),
                    e.getMessage());
            return results;
        }
        return results.stream().map(r -> r.withFindings(r.findings().stream()
                .filter(f -> f.line() != null || !known.getOrDefault(r.tool(), Set.of()).contains(f)).toList())).toList();
    }

    /**
     * Quota mensuel de l'offre gratuite atteint : pas d'analyse (ni clone, ni modèle), mais un check run
     * « neutral » explicite sur la PR, pour que personne ne prenne l'absence d'alerte pour un feu vert.
     */
    private void skipOverQuota(ScanJob job, QuotaPolicy.Quota q) {
        log.info("tâche {} : quota atteint pour l'installation {} ({}/{}) : PR non analysée", job.id(),
                job.installationId(), q.used(), q.limit());
        ensureLeaseOwner(job);
        String token = github.installationToken(job.installationId(), job.repoFullName());
        long reviewId = store.startReview(job.installationId(), job.repoFullName(), job.prNumber(), job.headSha());
        RepoConfig config = repoConfig(token, job);
        Lang lang = config.lang();
        String summary = lang.t("Cette pull request **n'a pas été analysée** : les {0} revues mensuelles de l'offre Découverte "
                + "sont utilisées. L'analyse reprendra le 1er du mois prochain, ou dès le passage à l'offre Équipe (revues "
                + "illimitées).", q.limit())
                + (billingUrl == null ? "" : "\n\n[" + lang.t("Gérer l'offre") + "](" + billingUrl + ")");
        store.finish(reviewId, "IGNOREE", 0, 0, BigDecimal.ZERO, false, "quota mensuel atteint");
        store.recordPublished(reviewId, "Non analysée : quota mensuel atteint", false, 0, config.blocking(), lang, summary);
    }

    /**
     * {@code .prsentinel.yml} lu au commit de BASE de la PR : la PR elle-même ne peut pas s'exclure de l'analyse.
     * Fichier absent : aucun réglage. Fichier invalide ou illisible : rien n'est ignoré (prudence).
     */
    private RepoConfig repoConfig(String token, ScanJob job) {
        if (job.baseSha() == null || !job.baseSha().matches("[0-9a-f]{40}")) {
            return RepoConfig.EMPTY;
        }
        try {
            return github.fileAt(token, job.repoFullName(), RepoConfig.FILE, job.baseSha(), RepoConfig.MAX_BYTES)
                    .map(RepoConfig::parse).orElse(RepoConfig.EMPTY);
        } catch (RuntimeException e) {
            log.warn("tâche {} : {} ignoré ({}) : toutes les alertes sont gardées", job.id(), RepoConfig.FILE,
                    e.getMessage());
            return RepoConfig.EMPTY;
        }
    }

    private void ensureLeaseOwner(ScanJob job) {
        if (!queue.extendLease(job, props.queue().lease())) {
            throw new LeaseLostException(job.id());
        }
    }

    private static ScanResult runScanner(Scanner scanner, Path source, Path reports) {
        try {
            ScanResult result = scanner.scan(source, reports);
            log.info("{} : {} alerte(s){}", result.tool(), result.findings().size(),
                    result.isOk() ? "" : ", erreur : " + result.error());
            return result;
        } catch (RuntimeException e) { // un scanner défaillant ne bloque pas les autres
            log.error("scanner {} : erreur inattendue", scanner.name(), e);
            return ScanResult.failed(scanner.name(), "erreur interne (" + e.getClass().getSimpleName() + ")");
        }
    }

    static void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = new ArrayList<>(walk.sorted(Comparator.reverseOrder()).toList());
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            log.warn("nettoyage incomplet de {}", root);
        }
    }
}
