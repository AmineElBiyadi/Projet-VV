# Avancement du projet VV — G4

Ce journal raconte le travail réalisé sur les tests du service G4. Nous y
notons les commandes exécutées, ce qu'elles nous ont appris et les résultats
obtenus. Il nous servira de base pour rédiger le rapport final.

## Notre objectif

Nous avons choisi le microservice **G4 — Coordination des transports** du
projet SGITU. Il gère notamment les lignes, les missions de véhicules et leurs
statuts. Notre objectif est d'étudier les tests existants, de corriger les
fragilités observées et d'ajouter des tests utiles, sans modifier le
comportement de l'application sans raison.

## Point de départ

Au début de nos essais, nous avons relevé l'état du dépôt et de l'environnement :

- branche : `feature/vv-g4-tests`
- commit de départ : `69492e6`
- Java local : `21.0.13.1`
- Java configuré dans le workflow G4 : Java 17

Nous avons aussi remarqué que le dépôt contenait déjà des modifications
locales (`service-coordination-transport/README.md`) et des documents non
suivis (`ANALYSE_VV_G4.md`, `README_TESTING_PROJECT.md`). Nous les avons
conservés sans les inclure dans les changements décrits ici.

## 1. Baseline : un test dépendait de l'ordre des données

Depuis `service-coordination-transport`, nous avons lancé la suite existante :

```bash
sh mvnw -B test
```

Le wrapper Maven étant appelé par `sh`, il n'est pas nécessaire de modifier
ses permissions. `-B` lance Maven en mode non interactif.

Résultat initial :

```text
Tests run: 21, Failures: 1, Errors: 0, Skipped: 0
LigneApiIntegrationTest.creationLigne_nominal:
JSON path "$[0].code" expected:<INT-L1> but was:<MIS-L1>
BUILD FAILURE
```

Le test créait correctement `INT-L1` : le POST répondait `201`, puis le GET
renvoyait bien la ligne. L'échec venait de l'assertion qui exigeait que
`INT-L1` soit le premier élément de la liste.

Pour comprendre pourquoi, nous avons lancé la classe seule :

```bash
sh mvnw -B -Dtest=LigneApiIntegrationTest test
```

Résultat : **3 tests réussis, aucun échec**. Dans la suite complète, le test
`MissionVehicleConflictIntegrationTest` s'exécute avant et crée une ligne
`MIS-L1`. Les deux classes utilisent le profil de test et la même base H2
(`jdbc:h2:mem:g4test;DB_CLOSE_DELAY=-1`). La réponse de la liste contenait
alors `MIS-L1` puis `INT-L1`.

Nous avons vérifié l'implémentation : `LigneService.findAll()` appelle
`ligneRepository.findAll()` et ne demande ni n'applique de tri. L'API ne
garantit donc pas que `INT-L1` soit en première position. Le problème se
trouvait dans l'hypothèse du test, pas dans la création de la ligne.

### Correction et essais

Nous avons d'abord essayé de sélectionner tous les codes avec
`$[*].code`, mais de comparer le résultat à une chaîne (`"INT-L1"`). Cette
version passait seule, puis échouait dans la suite complète car la réponse
contenait deux codes : `["MIS-L1", "INT-L1"]`.

Nous avons remplacé cette comparaison par un matcher Hamcrest qui vérifie que
la liste **contient** `INT-L1`, sans imposer son ordre :

```java
jsonPath("$[*].code").value(hasItem("INT-L1"))
```

Après cette correction :

| Exécution | Résultat |
|---|---|
| Classe `LigneApiIntegrationTest` seule | 3/3 tests réussis |
| Suite complète, première exécution | 21/21 tests réussis |
| Suite complète, exécution suivante | 21/21 tests réussis |

Cette correction rend le test indépendant de la position de la ligne. Elle ne
nettoie pas les données entre les tests ; ce point reste une piste d'amélioration
pour la suite.

## 2. Nouveau test : refuser la clôture d'une mission planifiée

Nous avons ensuite lu le contrôleur, le service, le DTO et l'énumération des
statuts de mission. Cette lecture a montré que :

- les statuts possibles sont `PLANIFIEE`, `EN_COURS`, `CLOTUREE` et `ANNULEE` ;
- `MissionService.cloturer()` n'accepte qu'une mission `EN_COURS` ;
- une clôture demandée depuis `PLANIFIEE` lève `BadRequestException` avant de
  modifier la mission ;
- `GlobalExceptionHandler` traduit cette exception en HTTP `400` et en
  `error: "BAD_REQUEST"` ;
- le DTO de réponse expose le statut dans le champ JSON `statut`.

À partir de ces règles, nous avons ajouté
`cloturerMissionPlanifiee_retourne400EtConserveLeStatut` dans
`MissionVehicleConflictIntegrationTest`. Le test crée une ligne et une mission
`PLANIFIEE`, tente de la clôturer, puis vérifie :

1. la réponse HTTP est `400` ;
2. le code d'erreur est `BAD_REQUEST` ;
3. après relecture, la mission est toujours `PLANIFIEE`.

Commandes lancées :

```bash
sh mvnw -B -Dtest=MissionVehicleConflictIntegrationTest#cloturerMissionPlanifiee_retourne400EtConserveLeStatut test
sh mvnw -B test
```

Résultats :

```text
Test ciblé : 1 test réussi, aucun échec — BUILD SUCCESS
Suite complète : 22 tests réussis, aucun échec — BUILD SUCCESS
```

Ce test vérifie une règle métier négative et confirme que l'opération refusée
ne change pas l'état de la mission. Comme les tests utilisent MockMvc et H2,
ils ne démontrent pas à eux seuls le comportement avec PostgreSQL réel ou avec
les microservices voisins.

### Cas nominal : clôturer une mission en cours

Nous avons ajouté `cloturerMissionEnCours_metAJourStatutEtDateDeFin` pour
couvrir le chemin accepté. Le test crée une mission `EN_COURS`, appelle la
clôture, puis vérifie la réponse `200`, le statut `CLOTUREE` et la présence de
`endedAt`. Il relit ensuite la mission et vérifie que le statut et la date de
fin sont bien enregistrés.

Le premier essai a échoué sur une comparaison exacte de la date : la réponse
immédiate contenait des nanosecondes, tandis que le retour de la base H2 avait
une précision à la microseconde. Nous avons vérifié l'écart et adapté
l'assertion pour tolérer au plus une microseconde, tout en vérifiant que la
valeur relue correspond à celle renvoyée par la clôture.

Résultats après cette adaptation :

| Exécution | Résultat |
|---|---|
| Test nominal seul | 1/1 réussi |
| Suite G4 complète | 23/23 tests réussis, aucun échec ni test ignoré |

Cette expérience nous rappelle qu'une assertion sur des données temporelles
doit tenir compte de la précision réellement conservée par la base de test.

## Changements réalisés

Les changements de code portent uniquement sur les tests :

- `LigneApiIntegrationTest` : l'assertion de liste ne dépend plus de l'ordre ;
- `MissionVehicleConflictIntegrationTest` : ajout d'un scénario de clôture
  invalide avec vérification de l'état conservé, et du chemin nominal avec
  vérification de l'état et de la date de fin après relecture ; ajout du
  scénario d'annulation d'une mission planifiée.
- `RouteDeviationDetectorTest` : ajout de cinq tests unitaires couvrant le
  seuil de déviation, les coordonnées absentes, l'absence de trajet et les
  arrêts sans coordonnées.
- `CoordinationEventServiceTest` : quinze tests unitaires sur la création,
  les recherches et filtres, les détections, la panne avec ou sans mission,
  l'annulation, la publication et les principaux chemins d'erreur.
- `IncidentImpactServiceTest` : neuf méthodes (onze exécutions) sur les
  statuts G9 `CONFIRME`, `RESOLU`, `REJETE` et inconnu, les entrées invalides,
  la demande manuelle et les consultations.
- `IncidentImpactServiceTest` et `CoordinationEventServiceTest` : assertions
  ajoutées sur le journal de supervision et le `payloadJson` après l'analyse
  PIT (partie 6).
- `IncidentImpactServiceTest` : test de caractérisation d'un même message G9
  reçu deux fois (partie 7).
- `pom.xml` : ajout du plugin PIT (mutation testing), lancé uniquement à la
  demande, sans effet sur `verify` ni sur la CI.

Aucun code de production n'a été modifié. Les résultats rapportés ici ont été
obtenus avec Java 21 et le profil de test utilisant H2, sauf la mesure de la
partie 5 (Java 25, voir cette partie). La validation sous
Java 17 a ensuite été vérifiée par le workflow G4 CI sur le commit `0aa701a` :
le workflow a réussi et a exécuté les tests puis l'étape de packaging avec
Temurin Java 17. Ce résultat ne couvre pas les changements ultérieurs
(isolation, annulation, JaCoCo et tests de détection) ; leur validation en CI
Java 17 reste à faire après le push.

## 3. Isolation des données de test

Le profil de test conserve la base H2 en mémoire tant que le contexte Spring
reste ouvert (`DB_CLOSE_DELAY=-1`). Les tests d'API créaient des lignes et des
missions sans les supprimer. Cela laissait des données entre les tests et
pouvait rendre leur résultat dépendant de l'ordre d'exécution.

Nous avons ajouté un nettoyage `@AfterEach` aux deux classes qui créent des
données par MockMvc : `LigneApiIntegrationTest` supprime sa ligne de test ;
`MissionVehicleConflictIntegrationTest` supprime les missions associées à ses
identifiants de véhicule, ses lignes de test et les journaux d'audit persistés
pendant ses scénarios. Les requêtes API restent ainsi dans leurs transactions
de service normales : les tests peuvent encore vérifier une relecture après
écriture avant que le nettoyage ne soit exécuté.

Nous avons envisagé `@Transactional` au niveau des tests, mais écarté cette
option : les appels MockMvc et la relecture seraient restés dans la même
transaction de test, ce qui aurait affaibli la vérification de la persistance
après écriture. Les missions et lignes sont supprimées par leurs identifiants
de test ; les journaux d'audit persistés sont vidés dans cette base H2 dédiée.
Le tampon de logs en mémoire n'est pas réinitialisé, mais aucun test actuel ne
vérifie son contenu. Les intégrations externes restent désactivées dans ce
profil.

Après ce changement, les deux classes d'API qui écrivent des données passent
ensemble : **7/7 tests réussis**. La suite complète passe : **23/23 tests
réussis, aucun échec ni test ignoré**.

## 4. Couverture dans Maven et la CI

La première mesure ponctuelle a nécessité un second essai : le premier rapport
signalait un décalage entre certaines classes et les données d'exécution. Nous
avons ensuite fait un `clean` et obtenu un rapport sans avertissement de
décalage. Cette mesure propre sert de référence plutôt que les chiffres
préliminaires de l'essai non nettoyé.

Nous avons ajouté JaCoCo `0.8.12` au `pom.xml` : l'agent mesure l'exécution des
tests et le rapport est produit à la phase Maven `verify`. La CI G4 exécute
maintenant `./mvnw -B -q verify` et conserve le rapport HTML/XML comme artefact
GitHub Actions pendant 14 jours. Aucun seuil n'est configuré : la couverture
est visible, mais ne fait pas échouer le build.

Résultats locaux sous Java 21, H2 et avec les intégrations externes désactivées.
La capture générale représente le premier `clean verify` (24 tests). Nous
avons ensuite ajouté cinq tests à `RouteDeviationDetector`, puis complété
`CoordinationEventService` avec quinze tests. Le dernier `clean verify` passe :
**44 tests, aucun échec ni test ignoré**.

| Mesure | Départ (24 tests) | Après `RouteDeviationDetector` (29) | Première série `CoordinationEventService` (33) | Service complété (44) |
|---|---:|---:|---:|---:|
| Lignes | 538 / 2 068 (**26,0 %**) | 569 / 2 068 (**27,5 %**) | 604 / 2 068 (**29,2 %**) | 677 / 2 068 (**32,7 %**) |
| Branches | 81 / 569 (**14,2 %**) | 98 / 569 (**17,2 %**) | 107 / 569 (**18,8 %**) | 113 / 569 (**19,9 %**) |
| Instructions | 2 545 / 9 280 (**27,4 %**) | 2 695 / 9 280 (**29,0 %**) | 2 838 / 9 280 (**30,6 %**) | 3 199 / 9 280 (**34,5 %**) |
| Méthodes | 109 / 420 (**26,0 %**) | 114 / 420 (**27,1 %**) | 122 / 420 (**29,0 %**) | 132 / 420 (**31,4 %**) |
| Classes | 50 / 96 (**52,1 %**) | 52 / 96 (**54,2 %**) | 54 / 96 (**56,2 %**) | 54 / 96 (**56,2 %**) |
| Tests exécutés | 24 | 29 | 33 | 44 |

![Rapport JaCoCo G4 — couverture de référence avant les tests de détection](service-coordination-transport/figures/fig_5_2_jacoco_baseline.png)

*Capture de référence après le premier `clean verify` : le package
`service.detection` était alors à 0 % en instructions et en branches ; les
contrôleurs à 10 % / 0 %, et les intégrations à 12 % / 4 %.*

Le nouveau fichier `RouteDeviationDetectorTest` vérifie cinq cas : point à
proximité du trajet (pas de déviation), point au-delà du seuil (déviation
détectée), coordonnées absentes, mission sans trajet et trajet sans arrêt
géolocalisé. La classe `RouteDeviationDetector` atteint maintenant **96,7 %**
de lignes et **83,3 %** de branches. Le package `service.detection` passe de
0 % à **20,4 %** des lignes et **18,5 %** des branches. À l'échelle du projet,
les lignes progressent de **1,5 point** et les branches de **3 points**. Les
chiffres ne remplacent pas la vérification des assertions et des règles métier.

### Prochaine étape : compléter les tests du package `service`

![Rapport JaCoCo G4 — couverture des classes du package service](service-coordination-transport/figures/fig_5_3_jacoco_service_coverage.png)

*Cette vue détaille le package `com.sgitu.g4.service` avant les tests de
`CoordinationEventService` : plusieurs services métier, dont
`CoordinationEventService` et `IncidentImpactService`, apparaissent à 0 %
d'instructions et de branches. Le package était alors couvert à 19,1 % en
lignes.*

![Rapport JaCoCo — méthodes restantes avant de compléter CoordinationEventService](service-coordination-transport/figures/fig_5_4_coordination_event_methods_before.png)

*Cette capture intermédiaire (après les quatre premiers tests du service)
montrait 73 lignes et 13 méthodes manquées, ainsi que six branches manquées
sur douze.*

Nous avons ensuite ajouté onze tests pour exercer `findAll`, `byType`,
`byStatus`, la recherche d'un événement présent, les détections retard,
déviation et panne, l'annulation d'une mission, les garde-fous et l'erreur de
sérialisation. La couverture de `CoordinationEventService` atteint **100 %**
des lignes et des branches (**94/94 lignes, 12/12 branches**). Le compteur
d'instructions est à **95,7 %** (462/483 ; le HTML l'affiche à 95 %) et le
compteur de méthodes à **84,2 %** (16/19).

![Rapport JaCoCo après les tests de CoordinationEventService](service-coordination-transport/figures/fig_5_5_coordination_event_methods_after.png)

*Résultat après le `clean verify` complet : toutes les lignes et branches sont
vertes. Les trois seules méthodes manquées sont les lambdas synthétiques
décrites ci-dessous.*

Voici les **15 tests** de `CoordinationEventServiceTest` et leur objectif :

| Test | Ce qu'il vérifie |
|---|---|
| `createUsesDefaultStatusAndOccurredAtAndPublishesEvent` | Valeurs par défaut, sauvegarde, publication et journalisation. |
| `createUsesRequestedStatusAndOccurredAtForExistingMission` | Statut/date fournis et association à une mission existante. |
| `createRejectsUnknownMissionWithoutSavingOrPublishing` | Mission absente : erreur et aucune sauvegarde/publication. |
| `findByIdThrowsWhenEventDoesNotExist` | Erreur lorsqu'un événement recherché est absent. |
| `findByIdReturnsMappedEventWhenPresent` | Retour correct d'un événement existant. |
| `listAndFilterMethodsReturnMappedEvents` | Résultats de `findAll`, `byType` et `byStatus`. |
| `detectDelayPersistsAndPublishesUsingCauseWhenStopIsBlank` | Retard enregistré et cause utilisée comme arrêt de repli. |
| `detectDelayUsesProvidedStopForNotifications` | Arrêt fourni transmis aux notifications G1/G5. |
| `detectDelayRejectsUnknownMission` | Détection de retard refusée si la mission n'existe pas. |
| `detectDeviationPersistsEventAndNotifiesConsumers` | Déviation enregistrée et notifiée à G1/G5/Kafka. |
| `detectBreakdownPersistsEventWithoutMission` | Panne enregistrée même sans mission associée. |
| `detectBreakdownLinksExistingMission` | Panne associée à la mission et notification G5. |
| `cancelMissionEventAnnulsMissionAndPublishesEvent` | Annulation d'une mission active et publication de l'événement. |
| `cancelMissionEventRejectsClosedMissionWithoutSideEffects` | Refus d'annuler une mission clôturée, sans effets de bord. |
| `detectionSerializationFailureReturnsBadRequestWithoutSavingEvent` | Erreur JSON retournée sans sauvegarder l'événement. |

Les trois méthodes que JaCoCo laisse manquées sont
`lambda$cancelMissionEvent$4`, `lambda$detectBreakdown$3` et
`lambda$detectDeviation$2`. Ce sont des fonctions synthétiques générées par
Java pour les fournisseurs d'exception de `orElseThrow`, pas des méthodes
métier publiques. Nous ne créons donc pas de tests visant directement ces
lignes synthétiques uniquement pour afficher 100 % dans le compteur
« méthodes » ; les tests appellent les méthodes publiques et vérifient leurs
résultats. Si un contrat d'erreur précis mérite un test supplémentaire, il
sera testé via la méthode publique concernée, pas via le nom `lambda$...`.
Ces tests sont des tests unitaires : dépôts et intégrations sont simulés. Ils
ne remplacent pas des tests d'intégration avec une vraie base, Kafka ou les
services G1/G5.

Le package `service` progresse de **19,1 % à 28,4 %** des lignes et de
**13,7 % à 18,3 %** des branches. À l'échelle du projet, le `clean verify`
complet atteint **32,7 %** de lignes et **19,9 %** de branches.

## 5. Tests unitaires d'IncidentImpactService

Avant ce lot, `IncidentImpactService` n'était pas couvert (**0/110 lignes,
0/36 branches**). La capture du package `service` présentée plus haut
(partie 4) le montre déjà à 0 % ; les tests ajoutés ensuite pour
`CoordinationEventService` ne l'ont pas exécuté.

Ce service enregistre l'impact des incidents G9 sur les missions et déclenche
les effets associés. Nous avons ajouté
`IncidentImpactServiceTest` : 9 méthodes de test, soit **11 exécutions** avec
les tests paramétrés. Les dépôts et les intégrations (G5, G7, G9, référentiel
véhicules, journal de supervision) sont simulés avec Mockito.

| Scénario | Ce qui est vérifié |
|---|---|
| `CONFIRME` | Alerte G5, véhicule signalé en incident, choix de la mission en cours, de la ligne et du libellé |
| `RESOLU` | Retour du véhicule à la normale, avec ou sans mission en cours ; aucune alerte G5 |
| `REJETE` ou statut inconnu | Enregistrement de l'impact sans autre action |
| Entrées invalides | Référence vide ou mission inexistante refusée, sans effet de bord |
| Demande manuelle | Accusé de réception envoyé à G9, alerte G5 et véhicule signalé |
| Consultations | Ressources présentes et absentes (`findAll`, `findById`, `findByMissionId`) |

Commandes lancées depuis `service-coordination-transport` :

```bash
sh mvnw -B -Dtest=IncidentImpactServiceTest test
sh mvnw -B clean verify
```

Résultats :

```text
Test ciblé : Tests run: 11, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS
Suite complète : Tests run: 55, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS
```

![Rapport JaCoCo du package service après les tests d'IncidentImpactService](service-coordination-transport/figures/fig_5_7_jacoco_incident_after.png)

*Package `service` après le `clean verify` complet : `IncidentImpactService`
est à 96 % des instructions et 83 % des branches ; le package atteint 35 % des
instructions et 29 % des branches (612 lignes manquées sur 1 002).*

![Rapport JaCoCo des méthodes d'IncidentImpactService](service-coordination-transport/figures/fig_5_8_jacoco_incident_methods.png)

*Toutes les méthodes d'`IncidentImpactService` sont exécutées (16/16, y compris
les lambdas). Les écarts restants se trouvent dans `writeJson` (38 %),
`resolveMission`, `buildPayloadJson`, `handleConfirme` et `handleResolu`.*

| Mesure (JaCoCo) | Avant (44 tests) | Après (55 tests) |
|---|---:|---:|
| Lignes d'`IncidentImpactService` | 0 / 110 (**0 %**) | 105 / 110 (**95,5 %**) |
| Branches d'`IncidentImpactService` | 0 / 36 (**0 %**) | 30 / 36 (**83,3 %**) |
| Lignes du package `service` | **28,4 %** | 390 / 1 002 (**38,9 %**) |
| Branches du package `service` | **18,3 %** | 78 / 262 (**29,8 %**) |
| Lignes du projet | 677 / 2 068 (**32,7 %**) | 796 / 2 069 (**38,5 %**) |
| Branches du projet | 113 / 569 (**19,9 %**) | 149 / 569 (**26,2 %**) |
| Instructions du projet | 3 199 / 9 280 (**34,5 %**) | 3 702 / 9 280 (**39,9 %**) |
| Méthodes du projet | 132 / 420 (**31,4 %**) | 149 / 420 (**35,5 %**) |

Le code de production n'a pas été modifié. Le total de lignes passe de 2 068 à
2 069 car cette mesure a été compilée avec un autre JDK (voir ci-dessous) ;
l'écart d'une ligne ne change pas les pourcentages de façon significative.

**Environnement de cette mesure.** Seul le JRE 21 est installé sur la machine
(pas de `javac`), Maven a donc utilisé **Java 25.0.5.1** (compilation en
`release 17`). JaCoCo 0.8.12 ne sait pas instrumenter les classes du JDK 25
(`Unsupported class file major version 69`) : ces erreurs s'affichent dans la
console mais ne concernent pas les classes de l'application, et les tests
passent. Une nouvelle mesure sous Java 17/21 (CI) reste à faire.

Les 5 lignes et 6 branches non couvertes correspondent aux erreurs de
sérialisation JSON et à quelques cas limites (véhicule absent, par exemple).

**Limites.** Ces tests unitaires ne valident ni Kafka, ni la base réelle, ni
les services G5, G7 et G9. À la lecture du code, `recordFromG9Kafka` ne
vérifie pas si la référence G9 a déjà été enregistrée : un même message reçu
deux fois créerait deux impacts et renverrait l'alerte G5.
`findByG9ReferenceIncident` existe dans le dépôt mais n'est pas utilisé. La
partie 7 décrit ce comportement par un test ; nous devons encore demander à
l'équipe s'il est voulu avant de modifier le code.

Nous poursuivrons avec les autres services métier peu couverts. Chaque lot
sera testé et mesuré avant de passer au suivant.

Après les services, les prochains lots envisagés sont :

1. **`ScheduleDelayDetector`** : proximité d'un arrêt, horaire absent ou
   correspondant au jour, passage en retard et distinction entre retard dans
   la tolérance et retard au-delà de la tolérance.
2. **Cooldown et processeur** : suppression d'une détection répétée, absence
   de mission `EN_COURS`, détection désactivée et traitement d'un statut de
   panne G7.
3. **Intégrations (`integration`)** : tester le décodage et le traitement des
   messages G7/G9, notamment un message valide et les entrées invalides ou
   incomplètes, sans dépendre de services externes réels.
4. **Contrôleurs (`controller`)** : compléter les parcours API importants
   avec les cas de validation, ressource absente/conflit et relecture après
   écriture, en priorisant les endpoints encore peu exercés.

La couverture JaCoCo indique quelles instructions et branches ont été
exécutées ; elle ne permet pas, à elle seule, de conclure qu'un comportement
est correctement testé. Pour comparer honnêtement les résultats, nous
relancerons `sh mvnw -B clean verify` après chaque série et garderons le même
code de production autant que possible. Après les tests de
`CoordinationEventService`, la couverture des packages `service`, `controller`
et `integration` est respectivement de **28,4 %**,
**10,2 %** et **12,1 %** des lignes.

Le rapport HTML local se trouve dans
`service-coordination-transport/target/site/jacoco/`. Après le push des commits
JaCoCo et annulation, vérifier leur exécution sur Java 17 et récupérer
l'artefact CI.

## 6. Mutation testing avec PIT

### Pourquoi une nouvelle méthode

Les parties précédentes utilisent toutes la même méthode : des tests
automatisés mesurés par JaCoCo. JaCoCo indique quelles lignes ont été
**exécutées**, mais pas si les tests **détectent une erreur** dans ces lignes.
Un test qui appelle une méthode sans vérifier son résultat augmente la
couverture sans rien protéger.

Le mutation testing répond à cette question. L'outil crée des **mutants** :
des copies du code contenant chacune une petite erreur (appel supprimé,
condition inversée, valeur de retour remplacée par `null` ou `""`, etc.). Il
lance les tests sur chaque mutant :

- si au moins un test échoue, le mutant est **tué** (*killed*) : les tests ont
  détecté l'erreur ;
- si tous les tests passent, le mutant **survit** (*survived*) : l'erreur
  passerait inaperçue ;
- si aucun test n'exécute la ligne, le mutant est **sans couverture**
  (*no coverage*).

Les mutants n'existent qu'en mémoire : le code source n'est pas modifié.

### Mise en place

Nous avons ajouté au `pom.xml` le plugin PIT `1.31.0` et son extension
JUnit 5 (`pitest-junit5-plugin` `1.2.3`). Le plugin n'est rattaché à aucune
phase Maven : `clean verify` et la CI restent inchangés, et l'analyse se lance
à la demande. Nous l'avons limitée aux deux services dont la couverture
JaCoCo est la plus élevée, avec leurs tests unitaires :

| Classe visée | Tests utilisés | Lignes JaCoCo |
|---|---|---:|
| `CoordinationEventService` | `CoordinationEventServiceTest` | 100 % |
| `IncidentImpactService` | `IncidentImpactServiceTest` | 95,5 % |

Commande, depuis `service-coordination-transport` (environ 30 secondes, sous
Java 25) :

```bash
sh mvnw -B test-compile org.pitest:pitest-maven:mutationCoverage
```

Le rapport est produit dans `target/pit-reports/` (HTML et CSV).

### Résultats

![Rapport PIT — résumé du projet](service-coordination-transport/figures/fig_6_3_pit_summary.png)

![Rapport PIT — détail par classe](service-coordination-transport/figures/fig_6_4_pit_classes.png)

| Classe | Lignes (PIT) | Mutants | Tués | Survivants | Sans couverture | Score de mutation | *Test strength* |
|---|---:|---:|---:|---:|---:|---:|---:|
| `CoordinationEventService` | 95/95 (100 %) | 32 | 28 | 1 | 3 | **88 %** | 97 % |
| `IncidentImpactService` | 106/111 (95 %) | 44 | 34 | 8 | 2 | **77 %** | 81 % |
| **Total** | 201/206 (98 %) | 76 | 62 | 9 | 5 | **82 %** | 87 % |

Le *test strength* ne compte que les mutants exécutés par les tests
(62/71) : il mesure la qualité des assertions là où le code est couvert. PIT
compte les lignes un peu différemment de JaCoCo (111 au lieu de 110 pour
`IncidentImpactService`).

Le résultat principal : `IncidentImpactService` est couvert à 95 % des lignes,
mais ses tests ne détectent que 77 % des erreurs introduites.

### Analyse des mutants survivants

![Rapport PIT — mutations d'IncidentImpactService](service-coordination-transport/figures/fig_6_5_pit_incident_mutations.png)

*Lignes en rouge : mutants survivants ou sans couverture. Les appels aux
services G5 et au référentiel véhicules (lignes 133, 135, 147) sont bien
vérifiés : leur suppression est détectée.*

Les neuf survivants se répartissent en deux familles.

**1. Journal de supervision non vérifié (6 mutants).** La suppression des
appels à `SupervisionLogService.add` (lignes 122, 137, 149, 155, 179) n'est
détectée par aucun test. Le cas le plus significatif est la ligne 121 : PIT
supprime **l'appel entier à `handleRejete`** et le test du statut `REJETE`
passe toujours. Ce test vérifie seulement qu'aucune alerte n'est envoyée ;
or, pour une fausse alerte, la seule trace laissée par le service est
justement l'entrée de journal. Le test ne distingue donc pas « `REJETE` a été
traité » de « rien n'a été fait ».

**2. Contenu JSON non vérifié (3 mutants).** `buildPayloadJson` et
`writeJson` (dans les deux services) peuvent renvoyer une chaîne vide sans
qu'aucun test n'échoue : aucun test ne contrôle le `payloadJson` enregistré.

Les cinq mutants sans couverture correspondent aux zones déjà signalées par
JaCoCo : fournisseurs d'exception `orElseThrow` de `CoordinationEventService`,
véhicule absent dans `resolveMission` et erreur de sérialisation dans
`buildPayloadJson`.

### Ce que cela apporte

- La couverture de lignes surestime la qualité des tests : 95 % de lignes
  pour 77 % de mutants tués.
- PIT désigne précisément les assertions manquantes, ligne par ligne, ce que
  JaCoCo ne fait pas.
- Les effets métier principaux (alerte G5, état du véhicule, choix de la
  mission) sont bien protégés ; les faiblesses portent sur la traçabilité
  (journal) et les données enregistrées (JSON).

### Limites

- L'analyse ne porte que sur deux classes ; l'étendre à tout le projet serait
  beaucoup plus long, surtout avec les tests Spring.
- Les mutateurs utilisés sont ceux par défaut de PIT ; d'autres familles de
  mutations existent.
- Un mutant survivant n'est pas toujours un défaut de test : certains peuvent
  être équivalents au code d'origine. Ici, les neuf survivants modifient un
  comportement observable (journal, JSON enregistré).

### Renforcement des tests à partir des mutants survivants

À partir des deux familles identifiées, nous avons ajouté des **assertions**
aux tests existants, sans créer de nouveau test ni modifier le code de
production :

| Test | Assertion ajoutée | Mutants visés |
|---|---|---|
| `CONFIRME` (Kafka) | Contenu du `payloadJson` (référence, statut, véhicule, message brut) et entrées de journal « impact enregistré » et « perturbation active » | `buildPayloadJson`, journal lignes 137 et 179 |
| `RESOLU` | Entrée de journal `RESOLU ref=…` | Journal ligne 149 |
| `REJETE` / statut inconnu | Entrée `INFO … REJETE ref=…` ou `WARN … Statut G9 non géré` (test paramétré avec `@CsvSource`) | Appel à `handleRejete` (ligne 121), journal lignes 122 et 155 |
| Demande manuelle | Contenu du `payloadJson` (référence, résumé, statut G7 du véhicule) | `writeJson` d'`IncidentImpactService` |
| Retard (`CoordinationEventService`) | `payloadJson` de la réponse et données sérialisées (`retardMinutes`, `cause`, `vehiculeStatut`) | `writeJson` de `CoordinationEventService` |

Le test `REJETE` vérifie maintenant la seule trace laissée par une fausse
alerte : il distingue « le statut a été traité » de « rien n'a été fait ».

La suite complète passe toujours : **55 tests, aucun échec ni erreur**
(`clean verify`, BUILD SUCCESS). Nous avons ensuite relancé PIT avec la même
configuration.

![Rapport PIT après renforcement — résumé](service-coordination-transport/figures/fig_6_6_pit_summary_after.png)

![Rapport PIT après renforcement — détail par classe](service-coordination-transport/figures/fig_6_7_pit_classes_after.png)

| Mesure PIT | Avant | Après |
|---|---:|---:|
| Mutants tués | 62 / 76 (**82 %**) | 71 / 76 (**93 %**) |
| Mutants survivants | 9 | **0** |
| Mutants sans couverture | 5 | 5 |
| *Test strength* | 62 / 71 (**87 %**) | 71 / 71 (**100 %**) |
| `IncidentImpactService` | 34 / 44 (**77 %**) | 42 / 44 (**95 %**) |
| `CoordinationEventService` | 28 / 32 (**88 %**) | 29 / 32 (**91 %**) |
| Couverture de lignes (PIT) | 201 / 206 (98 %) | 201 / 206 (98 %) |

![Rapport PIT après renforcement — mutations d'IncidentImpactService](service-coordination-transport/figures/fig_6_8_pit_incident_mutations_after.png)

*Les lignes 121, 122, 137, 149, 155 et 179, rouges lors de la première
analyse, sont maintenant tuées. La ligne 187 (véhicule absent dans
`resolveMission`) reste sans couverture.*

La couverture de lignes n'a pas changé, mais le score de mutation est passé
de 82 % à 93 % : les mêmes lignes sont exécutées, et les tests détectent
désormais les erreurs qu'on y introduit. Les cinq mutants restants ne sont
exécutés par aucun test (fournisseurs d'exception `orElseThrow`, véhicule
absent, erreur de sérialisation). Nous ne les avons pas ciblés dans ce lot.

## 7. Message G9 reçu deux fois : test de caractérisation

### Le problème

En lisant `IncidentImpactService` (partie 5), nous avions noté que
`recordFromG9Kafka` enregistre un nouvel impact pour chaque message reçu, sans
vérifier si la référence G9 est déjà connue. Le dépôt propose pourtant
`findByG9ReferenceIncident`, qu'aucun code n'appelle. Or un même message peut
arriver deux fois : Kafka peut le redélivrer, G9 peut le renvoyer. Le service
créerait alors deux impacts et enverrait deux alertes G5 aux usagers.

### Le test

Nous avons ajouté `memeMessageConfirmeRecuDeuxFoisEstTraiteDeuxFois` à
`IncidentImpactServiceTest`, en réutilisant les simulations Mockito de la
classe. Le test envoie deux fois le même message `CONFIRME`, puis vérifie :

1. deux impacts sont enregistrés, tous deux avec la référence `REF-1` ;
2. l'alerte G5 est envoyée deux fois ;
3. le véhicule est signalé deux fois en incident ;
4. `findByG9ReferenceIncident` n'est jamais appelé.

C'est un **test de caractérisation** : il décrit le comportement actuel, pas
le comportement souhaité. Nous ne savons pas encore si le doublon est voulu, et
notre objectif n'est pas de modifier le code de production sans l'accord de
l'équipe. Nous avons écarté l'autre option, qui consistait à écrire le
comportement attendu (un seul impact, une seule alerte) et à désactiver le test
avec `@Disabled` : un test désactivé n'est plus exécuté et ne signale plus
rien. Le test de caractérisation, lui, échouera le jour où le comportement
change, ce qui obligera à le revoir consciemment.

Commandes lancées depuis `service-coordination-transport`, cette fois sous
Java 21.0.13.1 :

```bash
sh mvnw -B -Dtest='IncidentImpactServiceTest#memeMessageConfirmeRecuDeuxFoisEstTraiteDeuxFois' test
sh mvnw -B clean verify
```

Résultats :

```text
Test ciblé : Tests run: 1, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS
Suite complète : Tests run: 56, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS
```

### Ce que le test ne montre pas

Les dépôts sont simulés : le test montre que le service ne se protège pas
contre le doublon, mais pas ce que fait une vraie base. En cherchant comment la
table est créée, nous avons trouvé une incohérence :

- le script `src/main/resources/db/postgresql-mission-incident-impacts.sql`
  crée un **index unique** sur `g9_reference_incident` ;
- l'entité `MissionIncidentImpact` ne déclare pas cette contrainte ;
- les tests construisent le schéma H2 à partir de l'entité
  (`ddl-auto: create-drop`) : il n'y a donc pas d'index unique en test ;
- aucun élément du projet n'applique ce script automatiquement (ni
  `spring.sql.init`, ni montage Docker ou Kubernetes) ; par défaut, la
  configuration principale laisse Hibernate créer la table depuis l'entité
  (`ddl-auto: update`).

Le comportement dépend donc de la façon dont la base a été créée. Avec l'index,
le second enregistrement devrait échouer ; comme les identifiants sont générés
en `IDENTITY`, l'insertion est exécutée dès `save`, donc avant l'alerte G5.
Mais si G9 réutilise la même référence quand le statut d'un incident passe de
`CONFIRME` à `RESOLU`, le message `RESOLU` serait lui aussi refusé et le
véhicule resterait signalé en incident. Ces hypothèses, tirées de la lecture du
code, ne peuvent être vérifiées que sur PostgreSQL : c'est l'objet de l'étape
suivante.

## Ce qu'il reste à faire

- Vérifier après push le rapport produit par la CI Java 17. Ne pas ajouter de
  seuil avant d'avoir stabilisé davantage les scénarios.
- Refaire la mesure sous Java 17/21 (le dernier `clean verify` local a
  utilisé Java 25).
- Demander à l'équipe si l'enregistrement en double d'un même message G9 est
  voulu (comportement décrit par un test, partie 7).
- Vérifier sur PostgreSQL réel (Testcontainers), avec le script SQL du
  projet, le comportement d'un message reçu deux fois et d'un `RESOLU` après
  un `CONFIRME` de même référence.
- Ajouter une analyse statique du code (SpotBugs, puis PMD et sa détection de
  code dupliqué CPD).
- Si le temps le permet, couvrir les cinq mutants PIT sans couverture
  (véhicule absent, erreur de sérialisation, `orElseThrow`).
- Continuer avec les autres services peu couverts. Ensuite, reprendre les tests de détection
  (`ScheduleDelayDetector`, cooldown, processeur), puis les intégrations et
  contrôleurs, en privilégiant les règles métier.
- Étudier, selon le temps disponible, les tests d'intégration PostgreSQL,
  Kafka et contrats REST.
- Mettre à jour le rapport final avec les commandes, les résultats et les
  limites observées.

## Reproduction

Depuis le répertoire `service-coordination-transport` :

```bash
# Suite complète + rapport JaCoCo
sh mvnw -B clean verify

# Test de relecture d'une ligne
sh mvnw -B -Dtest=LigneApiIntegrationTest test

# Tests API qui créent des données et les nettoient ensuite
sh mvnw -B -Dtest=LigneApiIntegrationTest,MissionVehicleConflictIntegrationTest test

# Nouveau test de clôture invalide
sh mvnw -B -Dtest=MissionVehicleConflictIntegrationTest#cloturerMissionPlanifiee_retourne400EtConserveLeStatut test

# Test nominal de clôture et de persistance de la date de fin
sh mvnw -B -Dtest=MissionVehicleConflictIntegrationTest#cloturerMissionEnCours_metAJourStatutEtDateDeFin test

# Test d'annulation d'une mission planifiée
sh mvnw -B -Dtest=MissionVehicleConflictIntegrationTest#annulerMissionPlanifiee_metAJourStatutEtDateDeFin test

# Tests unitaires du détecteur d'écart d'itinéraire
sh mvnw -B -Dtest=RouteDeviationDetectorTest test

# Tests unitaires du service des événements de coordination
sh mvnw -B -Dtest=CoordinationEventServiceTest test

# Tests unitaires du service d'impact des incidents G9
sh mvnw -B -Dtest=IncidentImpactServiceTest test

# Test de caractérisation : même message G9 reçu deux fois
sh mvnw -B -Dtest='IncidentImpactServiceTest#memeMessageConfirmeRecuDeuxFoisEstTraiteDeuxFois' test

# Mutation testing (PIT) sur IncidentImpactService et CoordinationEventService
sh mvnw -B test-compile org.pitest:pitest-maven:mutationCoverage
```

Les avertissements Mockito/Java Agent apparus pendant certaines exécutions ne
sont pas des échecs de tests. Les indicateurs de résultat sont le nombre
`Failures`, le code de sortie Maven et la ligne `BUILD SUCCESS` ou
`BUILD FAILURE`.
