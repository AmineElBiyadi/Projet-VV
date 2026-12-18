# Projet VV — Vérification et validation du microservice G4 (SGITU)

Projet du module **Vérification et Validation** (ESIR, semestre 7), réalisé en
binôme par **Amine El Biyadi** et **Ayman Makmani**.

## Le concept

Ce dépôt est un clone de **SGITU**, une application de gestion du transport
urbain construite en microservices (Java, Spring Boot). SGITU est un projet de
cours réalisé à l'ENSA de Tétouan (Génie Informatique 2, 2025–2026).

Nous avons étudié le microservice **G4 — Coordination des transports**
(dossier `service-coordination-transport/`). Il gère les lignes, les missions
des véhicules, et détecte les retards, les déviations et les pannes.

Le but du projet :

1. trouver les méthodes de vérification déjà en place ;
2. analyser ce qu'elles vérifient et ce qu'elles laissent de côté ;
3. proposer et ajouter des méthodes pour vérifier plus de choses.

## Ce que nous avons fait

| Méthode | Outil | Résultat |
|---|---|---|
| Rendre la suite de tests fiable | JUnit | un test qui dépendait de l'ordre est corrigé |
| Ajouter des tests sur la logique métier | JUnit 5, Mockito | de 21 à 56 tests, tous réussis |
| Mesurer la couverture (aussi dans la CI) | JaCoCo | lignes : 26 % → 38,5 % ; branches : 14,2 % → 26,2 % |
| Mesurer la qualité des tests | PIT (test de mutation) | score de mutation : 82 % → 93 % |
| Analyser le code sans l'exécuter | SpotBugs, PMD, CPD | vrais défauts trouvés dans du code non testé |

Proposé, mais pas réalisé : tests sur PostgreSQL (Testcontainers), tests
Kafka, tests de contrat entre groupes.

## Où trouver quoi

- `rapport-vv/rapport.pdf` : le rapport complet
- `service-coordination-transport/src/test/` : les tests
- `service-coordination-transport/pom.xml` : configuration de JaCoCo, PIT, SpotBugs, PMD et CPD
- `service-coordination-transport/figures/` : captures des rapports des outils
- `.github/workflows/g4-ci.yml` : la CI, qui lance les tests et garde le rapport de couverture

## Lancer les vérifications

Depuis le dossier `service-coordination-transport/` (Java 17 ou plus) :

```bash
sh mvnw -B clean verify                                           # tests + couverture JaCoCo
sh mvnw -B test-compile org.pitest:pitest-maven:mutationCoverage  # test de mutation PIT
sh mvnw -B clean compile spotbugs:spotbugs                        # SpotBugs
sh mvnw -B clean compile pmd:pmd                                  # PMD
sh mvnw -B pmd:cpd                                                # CPD (code copié)
```

Les rapports sont créés dans `target/` (par exemple `target/site/jacoco/index.html`).
