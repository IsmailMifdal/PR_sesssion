package io.prsentinel.review;

import io.prsentinel.billing.QuotaPolicy;
import io.prsentinel.notify.ReviewNotifier;
import io.prsentinel.agent.SafeFiles;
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
import io.prsentinel.webhook.JobQueue;
import io.prsentinel.webhook.ScanJob;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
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
     * @param checkRunId check « en cours » à conclure, ou {@code null} s'il n'a pas pu être créé
     */
    public record Notes(int ignoredByConfig, int preexisting, List<Dismissed> dismissed, RepoConfig.Blocking blocking,
            Lang lang, ReviewStore.PreviousReview previous, Long checkRunId, String detailsUrl) {}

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
            return;
        }
        QuotaPolicy.Quota q = quota.check(job.installationId());
        if (!q.allowed()) {
            skipOverQuota(job, q);
            return;
        }
        ensureLeaseOwner(job);
        String token = github.installationToken(job.installationId(), job.repoFullName());
        RepoConfig config = repoConfig(token, job);
        Lang lang = config.lang();
        Long check = openCheck(job, token, lang);
        if (!analyse(job, token, check, config)) {
            // Commit dépassé, ou nouvelle analyse demandée entre-temps : on ne laisse pas un check tourner pour rien.
            concludeQuietly(token, job, check, "cancelled", lang.t("Remplacée par une analyse plus récente"),
                    lang.t("Un push ou une demande plus récente a remplacé cette analyse."));
        }
    }

    /** Check visible sur la PR dès le début ; son absence n'empêche jamais l'analyse. */
    private Long openCheck(ScanJob job, String token, Lang lang) {
        if (job.checkRunId() != null) {
            return job.checkRunId(); // nouvel essai : on reprend le même
        }
        try {
            long id = github.startCheckRun(token, job.repoFullName(), props.github().checkName(), job.headSha(),
                    lang.t("Analyse de sécurité en cours"), lang.t("Semgrep, Gitleaks et Trivy, puis triage des alertes."));
            queue.attachCheckRun(job, id);
            return id;
        } catch (GitHubException e) {
            log.warn("tâche {} : check « en cours » non créé ({})", job.id(), e.getMessage());
            return null;
        }
    }

    private void concludeQuietly(String token, ScanJob job, Long check, String conclusion, String title, String summary) {
        if (check == null) {
            return;
        }
        try {
            github.concludeCheckRun(token, job.repoFullName(), check, props.github().checkName(), job.headSha(),
                    conclusion, title, summary, null);
        } catch (GitHubException e) {
            log.warn("tâche {} : check {} non conclu ({})", job.id(), check, e.getMessage());
        }
    }

    /**
     * La tâche a épuisé ses essais. Sans cette étape la PR n'afficherait rien, ou un check « en cours » à jamais, et
     * l'absence d'alerte passerait pour un feu vert : on échoue visiblement, avec de quoi relancer.
     */
    public void abandon(ScanJob job, String reason) {
        try {
            String token = github.installationToken(job.installationId(), job.repoFullName());
            RepoConfig config = repoConfig(token, job);
            CheckDecision d = CheckDecision.failed(config.blocking(), config.lang(),
                    "Analyse impossible : cette PR n'a pas été vérifiée", config.lang().t(
                            "{0} Relancez l'analyse avec le bouton « Re-run » de ce check, ou poussez un nouveau commit.",
                            config.lang().t(reason)));
            Publication.conclude(github, token, job.repoFullName(), queue.checkRunId(job), props.github().checkName(),
                    job.headSha(), d, null);
        } catch (RuntimeException e) { // app désinstallée, dépôt supprimé : il n'y a plus personne à prévenir
            log.warn("tâche {} : abandon non signalé sur la PR ({})", job.id(), e.getMessage());
        }
    }

    /** @return {@code false} si l'analyse est devenue inutile en cours de route (rien n'a été publié) */
    private boolean analyse(ScanJob job, String token, Long check, RepoConfig config) throws IOException, InterruptedException {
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
            List<String> contexts = kept.stream().map(f -> contextHash(source, f)).toList();
            log.info("tâche {} : {} alerte(s) sur les lignes modifiées (sur {}), {} ignorée(s) par {}, {} déjà sur la base",
                    job.id(), kept.size(), total(raw), ignored, RepoConfig.FILE, preexisting);

            if (queue.hasNewerJob(job) || queue.rerunRequested(job)) {
                log.info("tâche {} dépassée pendant le scan : pas de publication", job.id());
                return false;
            }
            ensureLeaseOwner(job);
            UsageMeter meter = new UsageMeter(props.agent());
            long reviewId = store.startReview(job.installationId(), job.repoFullName(), job.prNumber(), job.headSha());
            PublishOutcome outcome;
            try {
                List<ReviewStore.StoredFinding> stored = store.saveFindings(reviewId, kept,
                        kept.stream().map(f -> excerptHash(source, f)).toList(), contexts);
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
                List<Finding> stillOpen = open.stream().map(ReviewStore.StoredFinding::finding).toList();
                List<ScanResult> results = introduced.stream()
                        .map(r -> r.withFindings(r.findings().stream().filter(stillOpen::contains).toList())).toList();
                String fresh = github.installationToken(job.installationId(), job.repoFullName());
                Notes notes = new Notes(ignored, preexisting, dismissed, config.blocking(), config.lang(),
                        store.previousReview(job.repoFullName(), job.prNumber(), reviewId).orElse(null), check,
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
            return true;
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
        Lang lang = repoConfig(token, job).lang();
        String summary = lang.t("Cette pull request **n'a pas été analysée** : les {0} revues mensuelles de l'offre Découverte "
                + "sont utilisées. L'analyse reprendra le 1er du mois prochain, ou dès le passage à l'offre Équipe (revues "
                + "illimitées).", q.limit())
                + (billingUrl == null ? "" : "\n\n[" + lang.t("Gérer l'offre") + "](" + billingUrl + ")");
        github.concludeCheckRun(token, job.repoFullName(), job.checkRunId(), props.github().checkName(), job.headSha(),
                "neutral", lang.t("Non analysée : quota mensuel atteint"), summary, billingUrl);
        store.finish(reviewId, "IGNOREE", 0, 0, BigDecimal.ZERO, false, "quota mensuel atteint");
        store.markPublished(reviewId);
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

    /**
     * Recalcule un check après une décision humaine (alerte écartée ou rétablie) : ni clone, ni scan, ni modèle.
     *
     * @return {@code false} s'il n'y avait rien à recalculer
     */
    public boolean refreshOneCheck() {
        var claimed = store.claimCheckRefresh();
        if (claimed.isEmpty()) {
            return false;
        }
        var refresh = claimed.get();
        try {
            var facts = store.reviewFacts(refresh.reviewId()).orElse(null);
            if (facts != null) {
                CheckDecision d = CheckDecision.evaluate(facts.alerts(), facts.failedScanners(), facts.dismissed(),
                        facts.blocking(), facts.lang());
                github.concludeCheckRun(github.installationToken(facts.installationId(), facts.repo()), facts.repo(),
                        null, props.github().checkName(), facts.sha(), d.githubConclusion(), d.title(), d.summary(),
                        consoleUrl == null ? null : consoleUrl + "/console/revues/" + refresh.reviewId());
                store.recordConclusion(refresh.reviewId(), d.conclusion(), d.blocking(), facts.failedScanners(),
                        facts.blocking(), facts.lang());
                log.info("check de {}#{} recalculé : {}", facts.repo(), facts.pr(), d.githubConclusion());
            }
            store.finishCheckRefresh(refresh);
        } catch (GitHubException e) {
            log.warn("check de la revue {} non recalculé (essai {}) : {}", refresh.reviewId(), refresh.attempts(),
                    e.getMessage());
            if (e.isPermanent() || refresh.attempts() >= MAX_REFRESH_ATTEMPTS) {
                store.finishCheckRefresh(refresh);
            }
        }
        return true;
    }

    static final int MAX_REFRESH_ATTEMPTS = 6;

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

    /** Empreinte SHA-256 de la ligne signalée : on garde une trace sans jamais stocker le secret. */
    static String excerptHash(Path source, Finding f) {
        String material = f.tool() + "|" + f.ruleId() + "|" + f.path();
        if (f.line() != null) {
            material += SafeFiles.resolve(source, f.path()).flatMap(SafeFiles::readLines)
                    .filter(lines -> f.line() <= lines.size())
                    .map(lines -> "|" + lines.get(f.line() - 1).strip())
                    .orElse("|" + f.line());
        }
        return sha256(material);
    }

    /** Lignes prises en compte de part et d'autre de l'alerte pour {@link #contextHash}. */
    static final int CONTEXT_LINES = 3;

    /**
     * Empreinte du code signalé avec ses lignes voisines : c'est elle que vise une alerte écartée. Copier la même
     * ligne ailleurs, ou modifier le code autour, donne une autre empreinte et l'alerte revient. Pour une dépendance,
     * le message contient la version : un changement de version fait revenir l'alerte.
     */
    static String contextHash(Path source, Finding f) {
        String material = "ctx|" + f.tool() + "|" + f.ruleId() + "|" + f.path();
        if (f.line() == null) {
            return sha256(material + "|" + f.message());
        }
        return sha256(material + SafeFiles.resolve(source, f.path()).flatMap(SafeFiles::readLines)
                .filter(lines -> f.line() <= lines.size())
                .map(lines -> lines.subList(Math.max(0, f.line() - 1 - CONTEXT_LINES),
                                Math.min(lines.size(), f.lastLine() + CONTEXT_LINES)).stream()
                        .map(String::strip).collect(Collectors.joining("\n", "|", "")))
                .orElse("|" + f.line()));
    }

    private static String sha256(String material) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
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
