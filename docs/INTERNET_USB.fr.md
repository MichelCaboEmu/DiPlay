# Internet de l'iPhone par le câble (expérimental)

Avec CarPlay filaire, DiPlay peut donner la connexion mobile de l'iPhone à tout l'autoradio, par le même câble.

## Réglage, une seule fois

1. Dans DiPlay : **Réglages → Avancé → Connexion (expérimental) → Internet de l'iPhone par le câble**.
2. Sur l'iPhone : **Réglages → Partage de connexion → Autoriser d'autres utilisateurs**.
3. Pour que le partage se rallume tout seul, dans l'app **Raccourcis** : **Automatisation → + → CarPlay → Se connecte →
   Exécuter immédiatement**, puis l'action **Définir le partage de connexion : Activer**.
4. Rebranchez l'iPhone.

L'état s'affiche sous l'interrupteur dans DiPlay.

## Comment ça marche

- Pendant CarPlay filaire, l'iPhone présente deux interfaces réseau : NCM, que CarPlay utilise, et « Apple Ethernet »
  (classe `ff.fd.1`), celle du partage de connexion. DiPlay ouvre la seconde quand la session CarPlay est lancée.
- Android n'a besoin ni de root ni du pilote `ipheth` : DiPlay parle ce protocole lui-même et fait passer les paquets par
  le VPN local qu'il utilise déjà pour CarPlay.
- Si l'autoradio a déjà un accès à Internet qui fonctionne quand CarPlay démarre, il le garde et DiPlay n'y touche pas.
- Une erreur de cette liaison arrête Internet, pas CarPlay.

## Limites

- **Jamais essayé avec un vrai iPhone.** Que l'iPhone accepte de partager sa connexion pendant CarPlay sur le même câble
  reste à vérifier.
- IPv4 seulement. Les apps passent d'elles-mêmes en IPv4.
- Toutes les apps de l'autoradio consomment le forfait, y compris les mises à jour en arrière-plan.
- Android ne permet qu'un VPN à la fois : une autre app VPN ne peut pas fonctionner en même temps.
- L'opérateur doit autoriser le partage de connexion.
