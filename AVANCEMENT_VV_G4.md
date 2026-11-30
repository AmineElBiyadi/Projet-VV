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
  vérification de l'état et de la date de fin après relecture.

Aucun code de production n'a été modifié. Les résultats rapportés ici ont été
obtenus avec Java 21 et le profil de test utilisant H2. La validation sous
Java 17 a ensuite été vérifiée par le workflow G4 CI sur le commit `0aa701a` :
le workflow a réussi et a exécuté les tests puis l'étape de packaging avec
Temurin Java 17. Ce résultat précède le changement d'isolation ci-dessous ;
celui-ci reste à valider en CI.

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

## Ce qu'il reste à faire

- Mesurer la couverture du code avant de décider si JaCoCo et un seuil sont
  pertinents.
- Étudier, selon le temps disponible, les tests d'intégration PostgreSQL,
  Kafka et contrats REST.
- Mettre à jour le rapport final avec les commandes, les résultats et les
  limites observées.

## Reproduction

Depuis le répertoire `service-coordination-transport` :

```bash
# Suite complète
sh mvnw -B test

# Test de relecture d'une ligne
sh mvnw -B -Dtest=LigneApiIntegrationTest test

# Tests API qui créent des données et les nettoient ensuite
sh mvnw -B -Dtest=LigneApiIntegrationTest,MissionVehicleConflictIntegrationTest test

# Nouveau test de clôture invalide
sh mvnw -B -Dtest=MissionVehicleConflictIntegrationTest#cloturerMissionPlanifiee_retourne400EtConserveLeStatut test

# Test nominal de clôture et de persistance de la date de fin
sh mvnw -B -Dtest=MissionVehicleConflictIntegrationTest#cloturerMissionEnCours_metAJourStatutEtDateDeFin test
```

Les avertissements Mockito/Java Agent apparus pendant certaines exécutions ne
sont pas des échecs de tests. Les indicateurs de résultat sont le nombre
`Failures`, le code de sortie Maven et la ligne `BUILD SUCCESS` ou
`BUILD FAILURE`.
