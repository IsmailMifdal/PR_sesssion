/**
 * Traductions anglaises de la console. Clé : le texte français exact du gabarit ; valeur : sa traduction.
 * Un texte absent reste affiché en français (voir {@link ./i18n.ts}).
 */
export const EN: Record<string, string> = {
  // Commun
  'Aller au contenu': 'Skip to content',
  Langue: 'Language',
  Critique: 'Critical',
  Haute: 'High',
  Moyenne: 'Medium',
  Basse: 'Low',
  'Chargement impossible.': 'Could not load.',
  'Chargement impossible. Réessayez dans un instant.': 'Could not load. Try again in a moment.',
  Copié: 'Copied',
  Copier: 'Copy',
  Télécharger: 'Download',
  Enregistrer: 'Save',
  Envoyer: 'Send',
  Réessayer: 'Try again',
  OK: 'OK',
  '?': '?',
  '{p} %': '{p}%',

  // Coquille
  'Navigation de la console': 'Console navigation',
  Console: 'Console',
  Démarrage: 'Get started',
  "Vue d'ensemble": 'Overview',
  Revues: 'Reviews',
  Évaluation: 'Evaluation',
  'Réglages du dépôt': 'Repository settings',
  Compte: 'Account',
  Notifications: 'Notifications',
  Facturation: 'Billing',
  "Journal d'activité": 'Activity log',
  'Journal d’activité': 'Activity log',
  'Mon compte': 'My account',
  'Opérateur · tous les dépôts': 'Operator · all repositories',
  '{n} dépôt(s) visibles': '{n} visible repo(s)',
  'API connectée · statut du service': 'Connected API · service status',
  'Thème clair': 'Light theme',
  'Thème sombre': 'Dark theme',
  Déconnexion: 'Sign out',
  'Fermer le menu': 'Close menu',
  'Ouvrir le menu': 'Open menu',

  // Titres de page
  'Connexion · PR Sentinel': 'Sign in · PR Sentinel',
  'Statut · PR Sentinel': 'Status · PR Sentinel',
  "Vue d'ensemble · PR Sentinel": 'Overview · PR Sentinel',
  'Démarrage · PR Sentinel': 'Get started · PR Sentinel',
  'Revues · PR Sentinel': 'Reviews · PR Sentinel',
  'Revue · PR Sentinel': 'Review · PR Sentinel',
  'Facturation · PR Sentinel': 'Billing · PR Sentinel',
  'Notifications · PR Sentinel': 'Notifications · PR Sentinel',
  'Mon compte · PR Sentinel': 'My account · PR Sentinel',
  'Réglages du dépôt · PR Sentinel': 'Repository settings · PR Sentinel',
  "Journal d'activité · PR Sentinel": 'Activity log · PR Sentinel',
  'Évaluation · PR Sentinel': 'Evaluation · PR Sentinel',
  'Page introuvable · PR Sentinel': 'Page not found · PR Sentinel',

  // Vue d'ensemble
  'Activité de PR Sentinel sur vos dépôts.': 'PR Sentinel activity on your repositories.',
  'Toutes les revues': 'All reviews',
  "Chargement impossible. Vérifiez l'API et le jeton.":
    'Could not load. Check the API and the token.',
  'Bienvenue sur PR Sentinel': 'Welcome to PR Sentinel',
  "Installez l'app, choisissez vos dépôts et ouvrez une pull request de démonstration : le premier verdict arrive en une dizaine de secondes.":
    'Install the app, pick your repositories and open a demo pull request: the first verdict arrives in about ten seconds.',
  Commencer: 'Get started',
  'Voir un exemple': 'See an example',
  '{n} alertes analysées': '{n} alerts analysed',
  'Revues bloquantes': 'Blocking reviews',
  'fusion bloquée par le check': 'merge blocked by the check',
  'Fausses alertes écartées': 'False alarms dismissed',
  '{p} des alertes': '{p} of alerts',
  'Coût moyen': 'Average cost',
  '{c} $ au total': '${c} in total',
  'Durée moyenne': 'Average duration',
  'webhook → revue publiée': 'webhook → review published',
  '30 derniers jours': 'Last 30 days',
  '{r} revue(s) · {n} vrai(s) problème(s)': '{r} review(s) · {n} real issue(s)',
  '{e} fausse(s) alerte(s) écartée(s)': '{e} false alarm(s) dismissed',
  revues: 'reviews',
  'vrais problèmes': 'real issues',
  'fausses alertes écartées': 'false alarms dismissed',
  'coût du modèle': 'model cost',
  'Voir les données': 'Show data',
  Jour: 'Day',
  Critiques: 'Critical',
  Hautes: 'High',
  Moyennes: 'Medium',
  Basses: 'Low',
  'Tendance indisponible.': 'Trend unavailable.',
  'Gravité des vrais problèmes': 'Severity of real issues',
  '{n} au total': '{n} in total',
  'Triage des alertes': 'Alert triage',
  '{n} alertes': '{n} alerts',
  'Revues récentes': 'Recent reviews',
  'Tout voir': 'See all',
  "Aucune revue pour l'instant.": 'No reviews yet.',
  'Ouvrez une pull request sur un dépôt où la GitHub App est installée.':
    'Open a pull request on a repository where the GitHub App is installed.',
  '{v} vrai(s) · {f} écartée(s)': '{v} real · {f} dismissed',
  "Aucun vrai problème pour l'instant.": 'No real issues yet.',
  'Aucun vrai problème sur 30 jours': 'No real issues in 30 days',
  '{n} vrai(s) problème(s) en 30 jours, dont {c} critique(s)':
    '{n} real issue(s) in 30 days, {c} critical',
  'Vrais problèmes par jour et par gravité sur 30 jours. {s}.':
    'Real issues per day and severity over 30 days. {s}.',
  '{j} : {r} revue(s), {c} critique(s), {h} haute(s), {m} moyenne(s), {b} basse(s), {e} fausse(s) alerte(s) écartée(s)':
    '{j}: {r} review(s), {c} critical, {h} high, {m} medium, {b} low, {e} false alarm(s) dismissed',
  'Répartition par gravité : ': 'Breakdown by severity: ',
  'Vrais problèmes': 'Real issues',
  'Commentés sur la PR, avec correctif.': 'Commented on the PR, with a fix.',
  'À vérifier': 'To check',
  "L'agent manque de contexte : un humain tranche.": 'The agent lacks context: a human decides.',
  'Résumées dans la revue, sans commentaire en ligne.':
    'Summarised in the review, without inline comments.',

  // Revues
  'Chaque pull request analysée, avec son verdict et son coût.':
    'Every analysed pull request, with its verdict and cost.',
  'Export…': 'Exporting…',
  'Exporter (CSV)': 'Export (CSV)',
  'Rechercher un dépôt ou une PR': 'Search a repository or PR',
  'Dépôt ou n° de PR': 'Repository or PR number',
  Période: 'Period',
  '7 jours': '7 days',
  '30 jours': '30 days',
  '90 jours': '90 days',
  Tout: 'All',
  'Filtrer par gravité': 'Filter by severity',
  'Toutes gravités': 'All severities',
  'Raccourci :': 'Shortcut:',
  'pour rechercher,': 'to search,',
  Échap: 'Esc',
  'pour effacer.': 'to clear.',
  'Chargement impossible ({s}).': 'Could not load ({s}).',
  'Aucune revue pour ces filtres.': 'No reviews match these filters.',
  'Élargissez la période ou effacez la recherche.': 'Widen the period or clear the search.',
  'Pull request': 'Pull request',
  'Gravité max.': 'Max. severity',
  Check: 'Check',
  Vrais: 'Real',
  Écartées: 'Dismissed',
  Durée: 'Duration',
  Coût: 'Cost',
  Date: 'Date',
  Bloquante: 'Blocking',
  'Pages de résultats': 'Result pages',
  'Revues {a} à {b}': 'Reviews {a} to {b}',
  Précédentes: 'Previous',
  Suivantes: 'Next',
  'pr-sentinel-revues.csv': 'pr-sentinel-reviews.csv',
  'Export impossible pour le moment. Réessayez.': 'Export unavailable right now. Try again.',

  // Détail d'une revue
  'Exemple de revue, avec des données fictives : voici ce que PR Sentinel publie sur une pull request.':
    'Sample review with made-up data: this is what PR Sentinel posts on a pull request.',
  'Revue introuvable.': 'Review not found.',
  'Check en échec': 'Check failed',
  'Check réussi': 'Check passed',
  'Voir sur GitHub': 'View on GitHub',
  "Faille critique détectée : le check run bloque la fusion tant qu'elle n'est pas corrigée.":
    'Critical vulnerability found: the check run blocks the merge until it is fixed.',
  Alertes: 'Alerts',
  '{n} jetons': '{n} tokens',
  'Filtrer les alertes': 'Filter alerts',
  Toutes: 'All',
  'Raccourcis :': 'Shortcuts:',
  'alerte suivante,': 'next alert,',
  'alerte précédente.': 'previous alert.',
  'Alerte {i} sur {n}': 'Alert {i} of {n}',
  'Ouvrir cette ligne sur GitHub, au commit analysé':
    'Open this line on GitHub, at the analysed commit',
  'sévérité outil {s}': 'tool severity {s}',
  'Correctif proposé': 'Suggested fix',
  Confiance: 'Confidence',
  'Ce verdict est-il juste ?': 'Is this verdict right?',
  'Verdict juste': 'Verdict right',
  'Verdict faux': 'Verdict wrong',
  "Qu'est-ce qui est faux ? (facultatif, aide à améliorer l'agent)":
    "What's wrong? (optional, helps improve the agent)",
  'Ex. : l’entrée est déjà validée par le contrôleur.':
    'E.g. the input is already validated by the controller.',
  'Plus tard': 'Later',
  'Alerte non triée (agent inactif, plafond ou budget atteint) : elle compte comme bloquante.':
    'Untriaged alert (agent off, cap or budget reached): it counts as blocking.',
  'Aucune alerte dans cette catégorie.': 'No alerts in this category.',
  'Vrai problème': 'Real issue',
  'Fausse alerte': 'False alarm',
  'Non triée': 'Untriaged',
  Terminée: 'Completed',
  'En cours': 'In progress',
  'En échec': 'Failed',
  'Merci (exemple : rien n’est enregistré)': 'Thanks (sample: nothing is saved)',
  'Avis retiré': 'Feedback withdrawn',
  'Merci pour votre retour': 'Thanks for your feedback',
  'Échec de l’envoi, réessayez': 'Could not send, try again',
  'Commentaire envoyé, merci': 'Comment sent, thanks',

  // Réglages du dépôt
  'Choisissez les dossiers à ne pas analyser, puis ajoutez le fichier .prsentinel.yml à la racine du dépôt.':
    'Choose the folders not to analyse, then add the .prsentinel.yml file at the root of the repository.',
  'Aucun dépôt pour l’instant.': 'No repositories yet.',
  'Installez l’app GitHub sur un dépôt : il apparaîtra ici après sa première revue.':
    'Install the GitHub App on a repository: it will appear here after its first review.',
  Dépôt: 'Repository',
  '{n} alerte(s)': '{n} alert(s)',
  'Dossiers courants à exclure': 'Common folders to exclude',
  Tests: 'Tests',
  'Code de test et cas volontairement vulnérables': 'Test code and intentionally vulnerable cases',
  'Données de test': 'Test data',
  'Jeux de données, faux secrets d’exemple exclus des alertes de code':
    'Datasets; sample fake secrets excluded from code alerts',
  'Dépendances embarquées': 'Vendored dependencies',
  'Code tiers copié dans le dépôt': 'Third-party code copied into the repository',
  'Code généré': 'Generated code',
  'Fichiers produits par un outil, régénérés à chaque build':
    'Tool-generated files, rebuilt on every build',
  'Documentation et exemples': 'Docs and examples',
  'Extraits de code non exécutés en production': 'Code snippets that never run in production',
  'Autres motifs (un par ligne)': 'Other patterns (one per line)',
  '« ** » couvre tous les sous-dossiers, « * » un seul niveau. Chemins relatifs à la racine du dépôt.':
    '“**” matches all subfolders, “*” a single level. Paths are relative to the repository root.',
  '{n} motifs au plus.': '{n} patterns at most.',
  'Contenu du fichier': 'File content',
  'Commitez ce fichier sur la branche principale : il s’appliquera aux pull requests ouvertes vers elle.':
    'Commit this file to the main branch: it will apply to pull requests opened against it.',
  'Aperçu sur les revues passées': 'Preview on past reviews',
  'Fichier refusé par PR Sentinel : {e}.': 'File rejected by PR Sentinel: {e}.',
  'Alertes relevées': 'Alerts found',
  'Auraient été exclues': 'Would have been excluded',
  'Secrets conservés': 'Secrets kept',
  '{n} secret(s) se trouvent dans ces dossiers : ils resteront signalés, un secret commité est une fuite où qu’il soit.':
    '{n} secret(s) are in these folders: they will still be reported, a committed secret is a leak wherever it is.',
  'Fichier exclu': 'Excluded file',
  'Ces motifs n’auraient exclu aucune alerte passée de ce dépôt.':
    'These patterns would not have excluded any past alert of this repository.',
  'Choisissez des dossiers pour voir ce qui serait exclu.':
    'Pick folders to see what would be excluded.',
  'Aperçu indisponible pour le moment.': 'Preview unavailable right now.',
  // Messages de l'analyseur du fichier (API)
  'fichier trop gros': 'file too large',
  'YAML illisible': 'unreadable YAML',
  'la racine doit être un dictionnaire': 'the root must be a mapping',
  '« ignorer » doit être une liste de 50 motifs au plus':
    '“ignorer” must be a list of at most 50 patterns',
  'motif invalide dans « ignorer »': 'invalid pattern in “ignorer”',

  // Journal d'activité
  'Qui a fait quoi, et quand : connexions, réglages, paiements. Pour vos comptes GitHub et les personnes qui les partagent.':
    'Who did what, and when: sign-ins, settings, payments. For your GitHub accounts and the people who share them.',
  'Type d’action': 'Action type',
  'Toutes les actions': 'All actions',
  'Aucune activité pour l’instant.': 'No activity yet.',
  'Les connexions, changements de réglages et paiements apparaîtront ici.':
    'Sign-ins, settings changes and payments will appear here.',
  'compte supprimé': 'deleted account',
  'Pages du journal': 'Log pages',
  'Plus récentes': 'Newer',
  'Plus anciennes': 'Older',
  'Connexion à la console': 'Sign in to the console',
  'Réglages de notification modifiés': 'Notification settings changed',
  'Paiement ouvert': 'Checkout opened',
  'Portail de facturation ouvert': 'Billing portal opened',
  'Abonnement mis à jour': 'Subscription updated',
  'Données personnelles exportées': 'Personal data exported',
  'Slack ajouté': 'Slack added',
  'Slack retiré': 'Slack removed',
  'Slack remplacé': 'Slack replaced',
  'alertes Slack : critiques seulement': 'Slack alerts: critical only',
  'alertes Slack : tous les vrais problèmes': 'Slack alerts: all real issues',
  '{n} destinataire(s) e-mail': '{n} email recipient(s)',
  'rapport hebdomadaire activé': 'weekly report on',
  'rapport hebdomadaire désactivé': 'weekly report off',
  '{n} siège(s)': '{n} seat(s)',
  'avec période d’essai': 'with trial',
  'statut : {s}': 'status: {s}',
  'résiliation à la fin de la période': 'cancels at period end',
  actif: 'active',
  'en essai': 'trialing',
  résilié: 'cancelled',
  'paiement en retard': 'past due',
  impayé: 'unpaid',
  'en pause': 'paused',
  incomplet: 'incomplete',
  expiré: 'expired',

  // Statut (page publique)
  'Statut du service': 'Service status',
  'État en direct de PR Sentinel, actualisé toutes les 30 secondes.':
    'Live status of PR Sentinel, refreshed every 30 seconds.',
  'Vérifié à {h}': 'Checked at {h}',
  Composants: 'Components',
  Indicateurs: 'Indicators',
  'En attente': 'Queued',
  'Attente de la plus ancienne': 'Oldest wait',
  'Dernière revue traitée': 'Last review processed',
  'Revues sur 24 h': 'Reviews in 24 h',
  'Échecs sur 24 h': 'Failures in 24 h',
  'Aucune donnée de dépôt n’est affichée sur cette page : seulement des compteurs.':
    'No repository data is shown on this page: only counters.',
  'Tous les services fonctionnent': 'All systems operational',
  'Service dégradé : les revues peuvent être retardées': 'Degraded service: reviews may be delayed',
  'API injoignable': 'API unreachable',
  'Panne en cours': 'Outage in progress',
  'Vérification en cours…': 'Checking…',
  API: 'API',
  'Base de données': 'Database',
  'File d’attente des revues': 'Review queue',
  'L’API répond.': 'The API is responding.',
  'L’API ne répond pas.': 'The API is not responding.',
  'État inconnu tant que l’API ne répond pas.': 'Unknown while the API is not responding.',
  'La base de données répond.': 'The database is responding.',
  'La base de données ne répond pas.': 'The database is not responding.',
  'Les nouvelles pull requests ne peuvent pas être analysées.':
    'New pull requests cannot be analysed.',
  'Des pull requests attendent depuis {d} : les revues sont retardées.':
    'Pull requests have been waiting for {d}: reviews are delayed.',
  'La plupart des revues des dernières 24 heures ont échoué.':
    'Most reviews in the last 24 hours failed.',
  'Aucune pull request en attente.': 'No pull requests waiting.',
  'Les pull requests reçues sont en cours de traitement.':
    'Incoming pull requests are being processed.',
  Opérationnel: 'Operational',
  Dégradé: 'Degraded',
  'En panne': 'Down',

  // Notifications
  "Soyez prévenu d'une faille sans ouvrir la console.":
    'Get notified of a vulnerability without opening the console.',
  'Aucun compte à configurer.': 'No account to configure.',
  'Installez la GitHub App sur un compte ou une organisation, puis reconnectez-vous.':
    'Install the GitHub App on an account or organisation, then sign in again.',
  'Alerte Slack immédiate': 'Instant Slack alert',
  'Non disponible sur cette instance (SENTINEL_ENCRYPTION_KEY absente).':
    'Not available on this instance (SENTINEL_ENCRYPTION_KEY missing).',
  "Dans Slack : Apps → « Incoming Webhooks » → choisir le canal, puis coller l'URL ici. Elle est chiffrée et n'est plus jamais affichée.":
    'In Slack: Apps → “Incoming Webhooks” → pick the channel, then paste the URL here. It is encrypted and never shown again.',
  'Webhook enregistré': 'Webhook saved',
  'Remplacer le webhook': 'Replace the webhook',
  'URL du webhook': 'Webhook URL',
  'Prévenir pour': 'Notify for',
  'Les failles critiques (fusion bloquée)': 'Critical vulnerabilities (merge blocked)',
  'Tout vrai problème': 'Any real issue',
  'Envoyer un test': 'Send a test',
  Retirer: 'Remove',
  'Rapport hebdomadaire': 'Weekly report',
  "Non disponible sur cette instance (envoi d'e-mails non configuré).":
    'Not available on this instance (email sending not configured).',
  'Chaque lundi : revues de la semaine, failles par gravité, fausses alertes écartées, dépôts les plus exposés. Texte brut, sans pixel de suivi.':
    'Every Monday: the week’s reviews, vulnerabilities by severity, false alarms dismissed, most exposed repositories. Plain text, no tracking pixel.',
  'Destinataires (séparés par des virgules, 10 au plus)':
    'Recipients (comma-separated, 10 at most)',
  'equipe@exemple.fr, cto@exemple.fr': 'team@example.com, cto@example.com',
  'Envoyer le rapport chaque lundi': 'Send the report every Monday',
  'Recevoir le rapport maintenant': 'Get the report now',
  'Alerte Slack enregistrée.': 'Slack alert saved.',
  'Webhook Slack retiré.': 'Slack webhook removed.',
  'Rapport hebdomadaire enregistré.': 'Weekly report saved.',
  'Message de test envoyé dans Slack.': 'Test message sent to Slack.',
  'Rapport envoyé.': 'Report sent.',
  'Un test par minute au plus : réessayez dans un instant.':
    'One test per minute at most: try again in a moment.',
  "Vous n'avez pas accès à ce compte GitHub.": "You don't have access to this GitHub account.",
  'Opération impossible pour le moment.': 'Operation unavailable right now.',
  'Adresse invalide : collez l’URL d’un « Incoming Webhook » Slack (https://hooks.slack.com/services/…).':
    'Invalid address: paste the URL of a Slack “Incoming Webhook” (https://hooks.slack.com/services/…).',
  'Slack n’est pas activé sur cette instance (clé de chiffrement absente).':
    'Slack is not enabled on this instance (encryption key missing).',
  'Adresses e-mail invalides (10 au plus).': 'Invalid email addresses (10 at most).',
  'Enregistrez d’abord un webhook Slack.': 'Save a Slack webhook first.',
  'Enregistrez d’abord au moins une adresse (et l’envoi d’e-mails doit être configuré).':
    'Save at least one address first (and email sending must be configured).',
  'Slack a refusé le message : vérifiez le webhook.':
    'Slack rejected the message: check the webhook.',
  'L’envoi de l’e-mail a échoué.': 'Sending the email failed.',
  '< 90 s': '< 90 s',

  // Facturation
  'Offre et consommation de chaque compte GitHub où PR Sentinel est installé.':
    'Plan and usage of each GitHub account where PR Sentinel is installed.',
  "Paiement confirmé. L'offre Équipe s'active dans quelques secondes.":
    'Payment confirmed. The Team plan activates in a few seconds.',
  "Paiement annulé : rien n'a été facturé.": 'Payment cancelled: nothing was charged.',
  'Facturation désactivée sur cette instance.': 'Billing is disabled on this instance.',
  'Instance auto-hébergée ou Stripe non configuré : toutes les revues sont illimitées.':
    'Self-hosted instance or Stripe not configured: all reviews are unlimited.',
  'Aucun compte à gérer.': 'No account to manage.',
  'Installez la GitHub App PR Sentinel sur votre compte ou votre organisation, puis reconnectez-vous.':
    'Install the PR Sentinel GitHub App on your account or organisation, then sign in again.',
  Découverte: 'Free',
  Équipe: 'Team',
  Sièges: 'Seats',
  'Revues ce mois-ci': 'Reviews this month',
  illimitées: 'unlimited',
  "Le dernier paiement a échoué. Mettez à jour votre moyen de paiement pour garder l'offre Équipe.":
    'The last payment failed. Update your payment method to keep the Team plan.',
  "Gérer l'abonnement": 'Manage subscription',
  'Factures, moyen de paiement, sièges, résiliation.':
    'Invoices, payment method, seats, cancellation.',
  '{n} revues sur {q}': '{n} reviews out of {q}',
  "Quota atteint : les nouvelles pull requests ne sont plus analysées jusqu'au 1er du mois prochain.":
    'Quota reached: new pull requests are not analysed until the 1st of next month.',
  'Remis à zéro le 1er de chaque mois.': 'Resets on the 1st of every month.',
  "Passer à l'offre Équipe": 'Upgrade to the Team plan',
  'Revues illimitées, facturées par développeur.': 'Unlimited reviews, billed per developer.',
  "{n} jours d'essai gratuit, sans engagement.": '{n}-day free trial, no commitment.',
  Développeurs: 'Developers',
  "Démarrer l'essai": 'Start the trial',
  "S'abonner": 'Subscribe',
  'Voir les factures passées': 'See past invoices',
  'Comparer les offres': 'Compare plans',
  'Revues par mois': 'Reviews per month',
  Illimitées: 'Unlimited',
  'Semgrep, Gitleaks, Trivy + triage IA': 'Semgrep, Gitleaks, Trivy + AI triage',
  'Commentaires, correctifs, check run bloquant': 'Comments, fixes, blocking check run',
  Dépôts: 'Repositories',
  Illimités: 'Unlimited',
  Paiement: 'Payment',
  Gratuit: 'Free',
  'Par développeur, sans engagement': 'Per developer, no commitment',
  'Paiement sécurisé par Stripe : PR Sentinel ne voit ni ne stocke vos données de carte.':
    'Secure payment by Stripe: PR Sentinel never sees or stores your card details.',
  "Fin de l'essai": 'Trial ends',
  'Fin de l’abonnement': 'Subscription ends',
  'Prochaine facture': 'Next invoice',
  "Période d'essai": 'Trial',
  Actif: 'Active',
  'Paiement en retard': 'Past due',
  Résilié: 'Cancelled',
  Impayé: 'Unpaid',
  'Paiement à finaliser': 'Payment to complete',
  'Paiement expiré': 'Payment expired',
  'En pause': 'Paused',
  'Adresse de paiement inattendue : opération annulée.':
    'Unexpected payment address: operation cancelled.',
  "Ce compte est déjà abonné : utilisez « Gérer l'abonnement ».":
    'This account is already subscribed: use “Manage subscription”.',
  'Stripe est momentanément indisponible. Réessayez dans un instant.':
    'Stripe is temporarily unavailable. Try again in a moment.',

  // Mon compte
  'Vos données personnelles et vos droits.': 'Your personal data and your rights.',
  'Accès opérateur.': 'Operator access.',
  "Le jeton d'administration n'est pas un compte personnel : aucune donnée personnelle n'y est rattachée.":
    'The admin token is not a personal account: no personal data is attached to it.',
  Profil: 'Profile',
  'Nom et avatar viennent de votre profil GitHub et se mettent à jour à chaque connexion.':
    'Name and avatar come from your GitHub profile and update at every sign-in.',
  '{n} dépôt(s) visibles.': '{n} visible repo(s).',
  'Ce que nous conservons': 'What we keep',
  "Le code de vos pull requests n'est jamais conservé : cloné le temps de l'analyse, puis effacé.":
    'Your pull request code is never kept: cloned for the analysis, then deleted.',
  "Les résultats des revues sont effacés après {n} jours, et aussitôt si l'app est désinstallée.":
    'Review results are deleted after {n} days, and immediately if the app is uninstalled.',
  'Aucune donnée de carte bancaire : le paiement est traité par Stripe.':
    'No card data: payment is handled by Stripe.',
  'Politique de confidentialité complète': 'Full privacy policy (French)',
  'Télécharger mes données': 'Download my data',
  'Profil, dépôts et installations visibles, avis donnés sur les verdicts et journal d’activité, au format JSON.':
    'Profile, visible repositories and installations, verdict feedback and activity log, as JSON.',
  'Télécharger (JSON)': 'Download (JSON)',
  'Supprimer mon compte': 'Delete my account',
  "Efface votre profil, vos sessions, vos liens aux dépôts et vos avis. Les revues appartiennent au compte GitHub qui a installé l'app : pour les effacer, désinstallez l'app sur GitHub. Un abonnement en cours se résilie depuis la page Facturation.":
    'Deletes your profile, sessions, repository links and feedback. Reviews belong to the GitHub account that installed the app: to delete them, uninstall the app on GitHub. An active subscription is cancelled from the Billing page.',
  'Pour confirmer, saisissez votre login GitHub': 'To confirm, type your GitHub login',
  'Supprimer définitivement': 'Delete permanently',
  'Suppression impossible pour le moment. Réessayez ou écrivez-nous.':
    'Deletion unavailable right now. Try again or contact us.',

  // Évaluation
  'Banc de pull requests aux failles connues, avec pièges (fausses alertes attendues). Mesuré à chaque release.':
    'Benchmark of pull requests with known vulnerabilities, plus traps (expected false alarms). Measured at every release.',
  'Dernier passage :': 'Last run:',
  'mode {m}': 'mode {m}',
  '{n} cas': '{n} cases',
  'Objectif {g}': 'Target {g}',
  'Failles détectées': 'Vulnerabilities detected',
  'Bruit en moins': 'Noise removed',
  'Fausses alertes restantes': 'Remaining false alarms',
  'Temps par PR': 'Time per PR',
  'Coût par PR': 'Cost per PR',
  '< 0,01 $': '< $0.01',
  '≥ 70 %': '≥ 70%',
  '≤ 15 %': '≤ 15%',
  'Détail des cas': 'Case details',
  '{d} / {n} failles détectées': '{d} / {n} vulnerabilities detected',
  Cas: 'Case',
  Attendu: 'Expected',
  Résultat: 'Result',
  Faille: 'Vulnerability',
  Piège: 'Trap',
  Détectée: 'Detected',
  Manquée: 'Missed',
  Silencieux: 'Silent',
  "Aucun rapport d'évaluation publié.": 'No evaluation report published.',
  'Lancez le banc': 'Run the benchmark',
  ': le rapport apparaît ici.': ': the report appears here.',
  'Retours des utilisateurs': 'User feedback',
  'des verdicts notés jugés justes ({n} avis)': 'of rated verdicts judged right ({n} ratings)',
  'Aucun verdict contesté. Les 👎 donnés sur les revues apparaissent ici : ce sont les prochains cas à ajouter au banc.':
    'No disputed verdicts. 👎 given on reviews appear here: they are the next cases to add to the benchmark.',
  'Verdict contesté :': 'Disputed verdict:',
  'vrai problème': 'real issue',
  'fausse alerte': 'false alarm',
  'à vérifier': 'to check',
  'non trié': 'untriaged',

  // Démarrage
  "Quatre étapes, environ cinq minutes, jusqu'au premier verdict sur une vraie pull request.":
    'Four steps, about five minutes, to the first verdict on a real pull request.',
  'Voir un exemple de revue': 'See a sample review',
  '{n} / 4 étapes': '{n} / 4 steps',
  'Tout est prêt': 'All set',
  'Installer PR Sentinel sur GitHub': 'Install PR Sentinel on GitHub',
  'Sur votre compte ou votre organisation. Permissions minimales : lecture du code, écriture des commentaires de revue et des checks.':
    'On your account or organisation. Minimal permissions: read code, write review comments and checks.',
  '{n} installation(s) détectée(s).': '{n} installation(s) detected.',
  'Installer la GitHub App': 'Install the GitHub App',
  'Déjà installée ? Actualiser': 'Already installed? Refresh',
  "Lien d'installation non configuré (SENTINEL_GITHUB_APP_SLUG) : demandez-le à l'administrateur.":
    'Install link not configured (SENTINEL_GITHUB_APP_SLUG): ask your administrator.',
  'Choisir les dépôts à surveiller': 'Choose the repositories to watch',
  "Pendant l'installation, choisissez « All repositories » ou une sélection. Seules les pull requests de ces dépôts sont analysées.":
    'During installation, pick “All repositories” or a selection. Only pull requests of these repositories are analysed.',
  '{n} dépôt(s) surveillé(s).': '{n} repo(s) watched.',
  'Modifier la sélection': 'Change the selection',
  'Actualiser après avoir choisi les dépôts': 'Refresh after choosing repositories',
  'Ouvrir une pull request de démonstration': 'Open a demo pull request',
  "Dans un clone d'un dépôt surveillé, ces commandes ajoutent sur une nouvelle branche un fichier contenant une injection SQL volontaire. Ouvrez ensuite la pull request sur GitHub, sans la fusionner.":
    'In a clone of a watched repository, these commands add, on a new branch, a file with a deliberate SQL injection. Then open the pull request on GitHub, without merging it.',
  'En attente de la première revue… (actualisation automatique)':
    'Waiting for the first review… (auto refresh)',
  'Première revue reçue.': 'First review received.',
  'Lire le premier verdict': 'Read the first verdict',
  'Sur GitHub : un commentaire sur la ligne fautive avec le correctif, et un check qui bloque la fusion. Ici : le détail, la confiance et le coût de la revue.':
    'On GitHub: a comment on the faulty line with the fix, and a check that blocks the merge. Here: the details, confidence and cost of the review.',
  'Ouvrir la revue': 'Open the review',

  // Connexion
  "Moins d'alertes.": 'Fewer alerts.',
  'Plus de vraies failles.': 'More real vulnerabilities.',
  'Semgrep, Gitleaks et Trivy sur chaque PR': 'Semgrep, Gitleaks and Trivy on every PR',
  'Fausses alertes écartées par un agent': 'False alarms dismissed by an agent',
  'Correctifs applicables en un clic': 'One-click fixes',
  'La session reste dans cet onglet et expire au bout de 8 heures.':
    'The session stays in this tab and expires after 8 hours.',
  'Vous verrez les revues des dépôts où PR Sentinel est installé et auxquels vous avez accès.':
    'You will see reviews of repositories where PR Sentinel is installed and that you can access.',
  'Continuer avec GitHub': 'Continue with GitHub',
  "Accès opérateur (jeton d'administration)": 'Operator access (admin token)',
  "URL de l'API": 'API URL',
  Jeton: 'Token',
  'Se connecter avec le jeton': 'Sign in with the token',
  'En continuant, vous acceptez les': 'By continuing, you accept the',
  "conditions d'utilisation": 'terms of use',
  'et la': 'and the',
  'politique de confidentialité': 'privacy policy',
  '← Retour au site': '← Back to the site',
  'Connexion annulée sur GitHub.': 'Sign-in cancelled on GitHub.',
  'La connexion a expiré ou a été ouverte dans un autre onglet. Réessayez.':
    'The sign-in expired or was opened in another tab. Try again.',
  'GitHub a refusé la connexion. Réessayez dans un instant.':
    'GitHub refused the sign-in. Try again in a moment.',
  "URL de l'API absente ou non sécurisée : ouvrez l'accès opérateur pour la renseigner.":
    'API URL missing or not secure: open operator access to set it.',
  "L'API doit être en HTTPS (sauf localhost) et le jeton faire au moins 32 caractères.":
    'The API must use HTTPS (except localhost) and the token must be at least 32 characters.',
  'Connexion en cours…': 'Signing in…',
  'Lien de connexion invalide ou expiré.': 'Invalid or expired sign-in link.',

  // Page introuvable
  "Cette page n'existe pas": "This page doesn't exist",
  "Le lien est peut-être ancien ou mal recopié. Rien n'est cassé de votre côté.":
    'The link may be old or mistyped. Nothing is broken on your side.',
  'Ouvrir la console': 'Open the console',
  'Voir les revues': 'See reviews',
  "Retour à l'accueil": 'Back to home',
  'Se connecter': 'Sign in',
};
