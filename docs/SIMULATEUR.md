# Simulateur d'iPhone CarPlay

La version de test (« debug ») de DiPlay perso contient un iPhone simulé. Elle sert à essayer DiPlay dans un
émulateur Android Studio, sans iPhone, sans câble et sans clé d'authentification CarPlay.

## Lancer

1. Dans Android Studio, crée un émulateur tablette en paysage (essayé avec Android 10, 1024 × 600). Pour copier
   ton autoradio, crée un profil matériel avec sa résolution.
2. Glisse l'APK du simulateur sur la fenêtre de l'émulateur, ou lance `./gradlew :mobile:installDebug`.
3. Ouvre l'app **Simulateur CarPlay**, puis « Brancher l'iPhone et ouvrir CarPlay ».

Le bouton de connexion par câble de DiPlay utilise aussi l'iPhone simulé. L'app s'installe à côté de DiPlay perso
(`com.habitacle.diplay.hudtest`), avec ses propres réglages.

En ligne de commande, `plug`, `unplug`, `call` et `settings` remplacent les boutons :

    adb shell am start -n com.habitacle.diplay.hudtest/com.shilapi.xcertplay.simulator.SimulatorActivity -e do plug

Les touches de l'autoradio se simulent avec `adb shell input keyevent 87` (suivant), `88` (précédent) et `85` (lecture ou pause).

## Ce qui est réel

L'iPhone simulé parle à DiPlay par le vrai protocole, sur le réseau interne de l'émulateur : vérification
d'appairage, canal de contrôle chiffré, écran H.264 chiffré, touches, boutons, mode nuit, zones d'écran, musique et
informations du titre. L'icône de la voiture et son nom sont ceux que DiPlay envoie à l'iPhone.

## Ce qui n'est pas simulé

- La connexion elle-même : USB, Bluetooth, Wi-Fi, authentification Apple et premier appairage.
- Le vrai écran CarPlay. C'est l'iPhone qui le dessine ; celui-ci est une imitation avec ses propres dessins.
- Les vraies apps, Siri, le micro et l'audio des appels. L'appel simulé est seulement visuel.

Un essai réussi ici ne garantit donc pas que l'iPhone se connecte dans la voiture.

## Spotify

Dans le simulateur, l'écran Spotify montre un faux compte avec des titres inventés, sans connexion. Dès qu'un ID client est
saisi dans les réglages, l'app utilise le vrai Spotify. Voir [SPOTIFY_CARPLAY.fr.md](SPOTIFY_CARPLAY.fr.md).

## Où est le code

`mobile/src/debug/java/com/shilapi/xcertplay/simulator/`. La version normale ne le contient pas : elle garde seulement
le point d'entrée `SimulatedPhone`, qui reste vide.
