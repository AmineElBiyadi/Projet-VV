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
- `pom.xml` : ajout du plugin SpotBugs (analyse statique, partie 8), lui aussi
  lancé uniquement à la demande.
- `pom.xml` : ajout du plugin PMD avec le jeu de règles `quickstart` et sa
  détection de code dupliqué CPD (partie 9), lancés uniquement à la demande.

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

## 8. Analyse statique avec SpotBugs

### Pourquoi une nouvelle méthode

Toutes les méthodes utilisées jusqu'ici sont **dynamiques** : tests, JaCoCo et
PIT exécutent le code. Elles ne disent rien des lignes qu'aucun test
n'exécute, soit environ 60 % du projet (les contrôleurs et les intégrations
sont couverts à 10 % et 12 % environ). L'**analyse statique** examine le code
sans l'exécuter. SpotBugs lit le bytecode compilé et y recherche environ 400
motifs de bugs connus : déréférencement possible de `null`, valeur de retour
ignorée, synchronisation incorrecte, `equals` et `hashCode` incohérents, etc.

### Mise en place

Nous avons ajouté au `pom.xml` le plugin `spotbugs-maven-plugin` `4.10.5.0`.
Comme PIT, il n'est rattaché à aucune phase Maven : `clean verify` et la CI
restent inchangés. L'effort est réglé sur `Max` (analyse la plus poussée) ; le
seuil reste celui par défaut, qui ne retient que les alertes de priorité
moyenne ou haute.

Commandes, depuis `service-coordination-transport`, sous Java 21.0.13.1 :

```bash
sh mvnw -B clean compile spotbugs:spotbugs   # analyse, résultat dans target/spotbugsXml.xml
sh mvnw -B spotbugs:gui                      # interface graphique pour parcourir les alertes
```

Le premier essai a échoué avec `No plugin found for prefix 'spotbugs'` : la
commande avait été lancée depuis la racine du dépôt, qui n'a pas de
`pom.xml`. Maven doit être lancé dans le dossier du module ; le journal affiche
alors `Building SGITU G4 — Coordination des transports`.

### Premier résultat : 3 alertes

![SpotBugs — alertes de priorité moyenne](service-coordination-transport/figures/fig_8_1_spotbugs_summary.png)

*SpotBugs signale 3 alertes de priorité moyenne : un déréférencement possible
de `null` (catégorie Correctness) et deux synchronisations sur un objet de
`java.util.concurrent` (Multithreaded correctness).*

### Alerte 1 : `lineCode` peut lever une `NullPointerException`

![SpotBugs — déréférencement possible de null dans lineCode](service-coordination-transport/figures/fig_8_2_spotbugs_linecode_null.png)

*La ligne 125 de `G5ContractNotificationService` est surlignée. SpotBugs
précise lui-même qu'il ne peut pas savoir si la branche fautive est
atteignable.*

```java
private static String lineCode(Ligne ligne) {
    return ligne != null && StringUtils.hasText(ligne.getCode())
            ? ligne.getCode()
            : String.valueOf(ligne.getId());
}
```

Quand `ligne` vaut `null`, la condition est fausse et c'est la seconde branche
qui s'exécute : elle appelle `ligne.getId()` et lève une
`NullPointerException`. La vérification `ligne != null` protège la mauvaise
branche.

Pour savoir si le cas peut se produire, nous avons cherché les appelants. Deux
des trois appels (dans `post` et `postMissionFinDeService`) transmettent
`mission.getLigne()` sans vérification ; le troisième
(`postVehicleBreakdown`) vérifie la ligne avant l'appel. Or l'entité `Mission`
déclare sa ligne obligatoire (`@ManyToOne(optional = false)`) : une mission
enregistrée en base a toujours une ligne.

**Verdict : vrai positif, mais latent.** L'erreur de logique est réelle, mais
elle ne peut pas se produire aujourd'hui. Elle apparaîtrait si une mission
sans ligne était transmise, par exemple si la ligne devenait facultative.

### Alertes 2 et 3 : synchronisation sur une `ConcurrentLinkedDeque`

`SupervisionLogService` garde les derniers journaux en mémoire dans une
`ConcurrentLinkedDeque`, et ses méthodes `add` et `recent` y accèdent dans un
bloc `synchronized (buffer)`. SpotBugs signale ce mélange : les collections de
`java.util.concurrent` gèrent leur propre concurrence sans verrou, et un bloc
`synchronized` posé sur elles ne se coordonne pas avec leurs opérations
internes. C'est souvent le signe d'une protection mal comprise.

Ici, les deux seuls accès au tampon sont dans un bloc `synchronized` : l'ajout
d'une entrée suivi de la suppression des plus anciennes reste donc atomique.
**Verdict : pas de bug, mais une redondance.** Une simple `ArrayDeque`
protégée par le même verrou suffirait. Elle serait aussi plus efficace :
`size()`, appelée à chaque tour de la boucle de nettoyage, parcourt toute la
`ConcurrentLinkedDeque`, alors qu'elle est immédiate sur une `ArrayDeque`.

### Alertes de faible priorité : 11 alertes au total

Pour ne rien laisser de côté, nous avons relancé l'analyse en abaissant le
seuil :

```bash
sh mvnw -B clean compile spotbugs:spotbugs -Dspotbugs.threshold=Low
sh mvnw -B spotbugs:gui
```

Le seuil n'est volontairement pas fixé dans le `pom.xml` : une valeur écrite
dans le `pom.xml` l'emporterait sur l'option `-D` de la ligne de commande.

![SpotBugs — toutes les alertes, seuil abaissé](service-coordination-transport/figures/fig_8_3_spotbugs_low_threshold.png)

*Avec le seuil abaissé, SpotBugs signale 11 alertes : aux 3 alertes
précédentes s'ajoutent 8 alertes de faible priorité, en internationalisation
(3), performance (2) et code douteux (3).*

**`toUpperCase()` sans locale (3 alertes, internationalisation).**
`G9IncidentStatut.fromRaw`, `CoordinationDetectionUtils.isG7BreakdownStatut` et
`VehiculeReferentielService.parseStatutG7` mettent en majuscules les statuts
reçus de G7 et G9 avec `toUpperCase()`, qui dépend de la langue configurée sur
la machine. Nous avons vérifié l'effet avec un petit programme Java :

```text
fr_US -> CONFIRME | contains("CONFIRM")=true
tr_TR -> CONFİRME | contains("CONFIRM")=false
```

En turc, le `i` minuscule devient un `İ` pointé. Sur un serveur configuré en
turc, un statut `confirme` envoyé en minuscules par G9 ne serait donc plus
reconnu : il serait classé comme statut non géré, sans alerte G5. **Verdict :
vrai défaut, mais peu probable** : il faut à la fois un serveur en turc et un
statut écrit en minuscules. La correction est simple :
`toUpperCase(Locale.ROOT)`.

**Exception attrapée trop largement (3 alertes, code douteux).** SpotBugs
signale des blocs `catch (Exception e)`, qui attrapent aussi les erreurs
d'exécution imprévues.

- Dans les consommateurs Kafka G7 et G9, toute erreur est journalisée comme
  `Payload rejeté`, puis le message est abandonné. Cela inclut une erreur de
  base de données, comme le doublon refusé par l'index unique de la partie 7,
  ou un bug du code : l'erreur est alors présentée comme un message invalide
  de G7 ou G9. **Verdict : problème de conception.** Un message valide peut
  être perdu, et le journal en donne une fausse explication.
- Dans `IntegrationHealthProbe.ping`, toute erreur signifie que le service
  interrogé est indisponible (`DOWN`). **Verdict : comportement voulu.**

**Performance (2 alertes).**

- `G5NotificationClient.dispatchFallback` serait une méthode privée jamais
  appelée. En réalité, Resilience4j l'appelle par réflexion quand le circuit
  vers G5 est ouvert : elle est désignée par
  `@CircuitBreaker(fallbackMethod = "dispatchFallback")`. **Verdict : faux
  positif.** Une analyse statique ne voit pas les appels faits par réflexion ;
  les auteurs l'avaient d'ailleurs anticipé avec `@SuppressWarnings("unused")`.
- Dans `G3UserClient`, `new TypeReference<>() {}` crée une classe anonyme qui
  garde une référence vers l'objet englobant. C'est l'écriture habituelle avec
  Jackson. **Verdict : négligeable.**

### Le bruit de Lombok

Le projet utilise beaucoup Lombok : 55 des 142 fichiers Java de production
utilisent `@Getter`, `@Setter` ou `@Data`. Ces accesseurs générés déclenchent
habituellement de nombreuses alertes `EI_EXPOSE_REP` (un getter renvoie un
objet interne modifiable) et `EI_EXPOSE_REP2` (un setter conserve une référence
vers un objet modifiable reçu de l'extérieur). Nous avions prévu de les
filtrer, mais le premier résultat n'en contenait aucune.

L'explication se trouve dans le bytecode : Lombok marque les méthodes qu'il
génère avec l'annotation `@lombok.Generated` (vérifié avec `javap` sur
`MissionIncidentImpact.getMission()`), et SpotBugs ignore le code portant une
annotation `@Generated`. Pour mesurer ce bruit, nous avons désactivé
temporairement l'annotation avec un fichier `lombok.config`, relancé
l'analyse, puis supprimé le fichier :

```bash
echo "lombok.addLombokGeneratedAnnotation = false" > lombok.config
sh mvnw -B clean compile spotbugs:spotbugs
sh mvnw -B spotbugs:gui
rm lombok.config
```

![SpotBugs — résultat sans l'annotation @Generated de Lombok](service-coordination-transport/figures/fig_8_4_spotbugs_lombok_noise.png)

*Sans l'annotation, au seuil par défaut, SpotBugs signale 162 alertes. 159
sont dans la catégorie Malicious code vulnerability : 28 `EI_EXPOSE_REP` et
131 `EI_EXPOSE_REP2`, toutes sur des accesseurs générés. Les 3 alertes
analysées plus haut restent présentes.*

| Exécution (seuil par défaut) | Alertes | Dont accesseurs Lombok |
|---|---:|---:|
| Configuration du projet (`@Generated` présent) | 3 | 0 |
| `@Generated` désactivé | 162 | 159 |

Sans l'annotation, 98 % des alertes (159 sur 162) seraient du bruit, et les 3
alertes utiles seraient difficiles à repérer. Grâce à l'annotation, aucun
fichier d'exclusion n'est nécessaire. C'est aussi plus précis qu'un filtre :
exclure `EI_EXPOSE_REP` pour tout le projet masquerait aussi ces alertes dans
le code écrit à la main. L'annotation a un autre effet : JaCoCo s'en sert
également pour exclure le code Lombok de la couverture. Le fichier
`lombok.config` ne doit donc pas rester dans le projet, sous peine de fausser
aussi les mesures de la partie 4.

## 9. Analyse du code source avec PMD

### Ce que PMD apporte par rapport à SpotBugs

SpotBugs lit le bytecode compilé et cherche surtout des bugs. PMD lit le
**code source** et applique des règles plus larges : bonnes pratiques, style,
conception, erreurs fréquentes. Le même plugin Maven fournit aussi **CPD**
(*Copy/Paste Detector*), qui repère le code dupliqué. Utiliser les deux outils
permet aussi de voir si leurs résultats se recoupent.

### Mise en place

Nous avons ajouté au `pom.xml` le plugin `maven-pmd-plugin` `3.28.0` (PMD
7.17.0), lui aussi sans phase Maven. Sans configuration, le plugin applique un
petit jeu de règles par défaut : sur ce projet, il ne relevait que **3
violations**, toutes de style (2 imports inutiles, 1 paire de parenthèses
inutile). Nous avons donc choisi le jeu `quickstart`, recommandé par l'équipe
PMD comme point de départ (environ 200 règles) :

```xml
<rulesets>
    <ruleset>/rulesets/java/quickstart.xml</ruleset>
</rulesets>
```

Contrairement au seuil de SpotBugs, le jeu de règles ne peut pas être choisi
en ligne de commande : il doit figurer dans le `pom.xml`.

Commandes, depuis `service-coordination-transport` :

```bash
sh mvnw -B clean compile pmd:pmd
xdg-open target/reports/pmd.html
```

### Résultat : 41 violations dans 27 fichiers

| Règle | Catégorie | Priorité | Nombre |
|---|---|---:|---:|
| `GuardLogStatement` | Bonnes pratiques | 2 | 19 |
| `PreserveStackTrace` | Bonnes pratiques | 3 | 7 |
| `UnnecessaryAnnotationValueElement` | Style | 3 | 6 |
| `UseLocaleWithCaseConversions` | Erreurs fréquentes | 3 | 3 |
| `UnnecessaryImport` | Style | 4 | 2 |
| `MethodNamingConventions` | Style | 1 | 1 |
| `UseUtilityClass` | Conception | 3 | 1 |
| `LambdaCanBeMethodReference` | Style | 3 | 1 |
| `UselessParentheses` | Style | 4 | 1 |

Le rapport HTML classe les violations par priorité, de 1 (la plus haute) à 4.

### Priorité 1 : un faux positif

![PMD — priorité 1 et début de la priorité 2](service-coordination-transport/figures/fig_9_1_pmd_priority1_2.png)

*La seule violation de priorité 1 porte sur le nom
`existsByVehiculeIdAndLigne_IdAndStatut` dans `AffectationRepository`.*

PMD signale le tiret bas, contraire aux conventions de nommage Java. Mais ce
nom suit la convention de **Spring Data**, qui construit la requête SQL à
partir du nom de la méthode : `Ligne_Id` désigne l'identifiant de la ligne
associée. Renommer la méthode casserait la requête. **Verdict : faux
positif.** La priorité attribuée par l'outil ne reflète donc pas toujours
l'importance réelle.

### Priorité 2 : journalisation non protégée (19 violations)

![PMD — suite des violations GuardLogStatement](service-coordination-transport/figures/fig_9_2_pmd_guardlog.png)

*Les 19 violations de priorité 2 sont toutes des `GuardLogStatement`.*

La règle demande d'entourer chaque appel de journalisation d'un test du niveau
actif (`if (log.isDebugEnabled())`), pour ne pas calculer les arguments d'un
message qui ne sera pas écrit. Nous avons relevé le niveau des 19 appels : 12
`warn`, 5 `info`, 1 `error` et 1 `debug`. La configuration du projet
journalise à partir du niveau `INFO` (`logging.level.root: INFO`) : 18 des 19
messages sont donc toujours écrits, et le test serait inutile. **Verdict :
négligeable.**

### Priorité 3 : traces d'exception perdues et faux positifs

![PMD — début de la priorité 3](service-coordination-transport/figures/fig_9_3_pmd_priority3.png)

*Début de la priorité 3 : `UseUtilityClass`, `LambdaCanBeMethodReference` et
`UnnecessaryAnnotationValueElement`.*

- `UseUtilityClass` sur `G4Application` : la classe principale de Spring Boot
  doit pouvoir être instanciée par Spring. **Verdict : faux positif.**
- `LambdaCanBeMethodReference` et `UnnecessaryAnnotationValueElement` (7
  violations) : écritures plus courtes possibles. **Verdict : style.**

![PMD — violations PreserveStackTrace](service-coordination-transport/figures/fig_9_4_pmd_preserve_stacktrace.png)

*Les violations `PreserveStackTrace` : une exception est attrapée puis
remplacée par une nouvelle, sans conserver l'originale.*

`PreserveStackTrace` (7 violations) signale une exception attrapée puis
remplacée par une `BadRequestException` qui ne garde pas l'exception
d'origine : sa trace, qui indique où et pourquoi l'erreur s'est produite, est
perdue. Nous avons lu les sept cas :

| Cas | Nombre | Verdict |
|---|---:|---|
| Identifiant mal formé (`G3UserClient` : `chauffeurId` non numérique ; `VehiculeReferentielService` : UUID invalide) | 2 | **Acceptable** : l'erreur vient de la requête, et le message suffit. |
| G7 injoignable (`G7VehicleClient`, 2 cas) | 2 | **Vrai problème** : la cause est perdue, et une panne de G7 est renvoyée comme HTTP `400`, c'est-à-dire comme une erreur du client. |
| Échec de sérialisation JSON (`CoordinationEventService`, `IncidentImpactService`) | 2 | **Vrai problème** : erreur interne au service, perdue et renvoyée comme HTTP `400`. |
| Suppression d'un arrêt (`ArretService`) | 1 | **Vrai problème** : `catch (Exception)` remplace toute erreur, même une panne de base, par « référencé ? ». |

La cause commune se trouve dans `BadRequestException` : elle n'a qu'un
constructeur avec un message, sans paramètre pour l'exception d'origine. Même
en le voulant, le code ne pourrait pas conserver la trace.

### Recoupement avec SpotBugs et priorité 4

![PMD — conversions de casse et priorité 4](service-coordination-transport/figures/fig_9_5_pmd_locale_priority4.png)

*Les 3 `UseLocaleWithCaseConversions` et les 3 violations de priorité 4.*

Les 3 violations `UseLocaleWithCaseConversions` désignent exactement les trois
appels `toUpperCase()` sans locale trouvés par SpotBugs (partie 8). Deux
outils différents, l'un sur le bytecode, l'autre sur le source, aboutissent
au même défaut : cela renforce le diagnostic. Les 3 violations de priorité 4
(imports inutiles, parenthèses inutiles) relèvent du style.

### Bilan PMD

| Verdict | Violations | Nombre |
|---|---|---:|
| Vrai problème | `PreserveStackTrace` (5 cas), `toUpperCase()` sans locale (3, déjà vus par SpotBugs) | 8 |
| Acceptable ou négligeable | `PreserveStackTrace` (2 cas), `GuardLogStatement` (19) | 21 |
| Faux positif | `MethodNamingConventions`, `UseUtilityClass` | 2 |
| Style | imports, parenthèses, annotations, lambda | 10 |

PMD produit plus d'alertes que SpotBugs (41 contre 11), mais une part plus
faible est utile : 8 sur 41. Il apporte surtout un point que SpotBugs n'avait
pas relevé : la perte des causes d'erreur, qui gênerait le diagnostic d'une
panne en production. Ses faux positifs viennent, comme pour SpotBugs, des
conventions des frameworks (Spring Data, Spring Boot) que l'outil ne connaît
pas.

### Code dupliqué avec CPD

CPD compare le code source par suites de *tokens* (mots-clés, noms,
symboles) et signale les blocs identiques. Par défaut, un bloc doit compter au
moins 100 tokens, soit une dizaine de lignes.

```bash
sh mvnw -B pmd:cpd
xdg-open target/reports/cpd.html
```

![CPD — bloc dupliqué dans HoraireService](service-coordination-transport/figures/fig_9_6_cpd_horaire.png)

*CPD trouve un seul bloc dupliqué : 11 lignes (121 tokens), présentes aux
lignes 32 et 76 de `HoraireService`.*

Le bloc apparaît dans `create` et dans `update`. Il recherche le trajet, puis
l'arrêt s'il est fourni, vérifie que l'arrêt appartient à la même ligne que le
trajet et valide le jour de la semaine. C'est une **règle métier écrite deux
fois** : si elle change, il faudra la modifier aux deux endroits, sinon la
création et la modification d'un horaire n'appliqueront plus la même règle.
**Verdict : vrai positif**, qui concerne la maintenabilité. Une méthode privée
commune aux deux opérations supprimerait la duplication.

Nous avons aussi abaissé le seuil à 50 tokens
(`sh mvnw -B pmd:cpd -DminimumTokens=50`). CPD trouve alors **8 blocs**,
93 lignes au total. En plus du bloc de `HoraireService`, ce sont surtout des
répétitions attendues dans les entités JPA : les mêmes déclarations de champs
et le même horodatage `createdAt` / `updatedAt` (`@PrePersist`, `@PreUpdate`),
répété dans 7 entités. Les autres blocs sont de courts extraits de 5 à 10
lignes, par exemple le début commun des deux détecteurs
(`RouteDeviationDetector`, `ScheduleDelayDetector`). Le seuil par défaut est
donc adapté à ce projet : il ne fait ressortir que la duplication qui compte.

### Bilan de l'analyse statique

| Outil | Ce qu'il analyse | Alertes | Utiles |
|---|---|---:|---:|
| SpotBugs (partie 8) | Bytecode : bugs probables | 11 | 8 |
| PMD, `quickstart` | Source : bonnes pratiques, style, conception | 41 | 8 |
| CPD | Source : code dupliqué | 1 | 1 |

Ici, « utiles » regroupe les vrais défauts, les problèmes de conception et les
redondances à discuter.

Par rapport aux tests, l'analyse statique a trois avantages : elle couvre
tout le code, y compris les 60 % que les tests n'exécutent pas ; elle se met
en place en quelques minutes ; et elle a trouvé des défauts qu'aucun test
n'avait révélés (`lineCode`, conversions de casse, causes d'erreur perdues,
règle dupliquée). Ses limites sont tout aussi nettes : elle ne sait pas si un
défaut peut réellement se produire, elle ignore les conventions des
frameworks, et chaque alerte demande une lecture du code. Elle complète donc
les tests sans les remplacer. Comme dans le reste du projet, nous n'avons pas
modifié le code de production : les défauts sont documentés, et leur
correction relève de l'équipe G4.

### Bilan des 11 alertes

| Verdict | Alertes | Nombre |
|---|---|---:|
| Vrai défaut | `lineCode` (latent), `toUpperCase()` sans locale (×3) | 4 |
| Problème de conception | `catch (Exception)` des consommateurs Kafka G7 et G9 | 2 |
| Redondance sans bug | `synchronized` sur `ConcurrentLinkedDeque` (×2) | 2 |
| Faux positif ou négligeable | `dispatchFallback`, `TypeReference`, `ping` | 3 |

SpotBugs produit peu d'alertes sur ce projet, et la plupart sont utiles :
8 sur 11 désignent un vrai défaut ou un point de conception à discuter. Il
trouve des erreurs qu'aucun test n'avait relevées, notamment dans du code
jamais exécuté par les tests. Ses limites apparaissent aussi : il ne sait pas
si une branche est atteignable (`lineCode`) et ne voit pas les appels faits
par réflexion (`dispatchFallback`). Chaque alerte demande donc une lecture du
code avant de conclure.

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

# Analyse statique (SpotBugs), puis interface graphique des résultats
sh mvnw -B clean compile spotbugs:spotbugs
sh mvnw -B spotbugs:gui

# SpotBugs avec les alertes de faible priorité
sh mvnw -B clean compile spotbugs:spotbugs -Dspotbugs.threshold=Low

# Analyse du code source (PMD), rapport dans target/reports/pmd.html
sh mvnw -B clean compile pmd:pmd

# Code dupliqué (CPD), rapport dans target/reports/cpd.html
sh mvnw -B pmd:cpd
```

Les avertissements Mockito/Java Agent apparus pendant certaines exécutions ne
sont pas des échecs de tests. Les indicateurs de résultat sont le nombre
`Failures`, le code de sortie Maven et la ligne `BUILD SUCCESS` ou
`BUILD FAILURE`.
