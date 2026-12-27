# Spotify dans CarPlay (expérimental)

DiPlay dessine lui-même un écran Spotify par-dessus l'image de CarPlay. L'app Spotify de l'iPhone n'est pas utilisée
pour l'affichage : DiPlay parle directement à Spotify par sa Web API. La musique est jouée par l'appareil choisi dans
l'écran de lecture : l'app Spotify de l'autoradio, celle de l'iPhone ou un autre appareil Spotify Connect.

## Mise en route

1. Sur [developer.spotify.com/dashboard](https://developer.spotify.com/dashboard), créer une app, cocher « Web API » et
   ajouter comme adresse de redirection celle que DiPlay affiche (`com.habitacle.diplay://spotify` pour la version normale).
2. Dans DiPlay : **Réglages → Véhicule → Bouton voiture dans CarPlay**, activer **Spotify dans CarPlay**, coller l'ID
   client, puis **Se connecter à Spotify**. Un compte Premium et Internet sur l'autoradio sont nécessaires.
3. Reconnecter CarPlay : l'icône de la voiture est devenue Spotify.
4. À la première ouverture, ajuster la largeur de la barre CarPlay. L'iPhone ne dit pas à DiPlay où il la dessine.

## Ce que DiPlay peut imiter

- **Écran d'accueil :** l'icône et le nom sont dessinés par l'iPhone. CarPlay n'accepte qu'une icône de voiture : Spotify
  prend la place de l'icône d'origine ou de l'app choisie.
- **Plein écran :** les mesures viennent des figures du
  [CarPlay Developer Guide](https://developer.apple.com/carplay/documentation/CarPlay-App-Programming-Guide.pdf) d'Apple.
  La barre de CarPlay reste celle de l'iPhone. Son bouton d'accueil ferme Spotify, ses apps s'ouvrent normalement.
- **Partage d'écran :** le bouton en haut met Spotify à côté de CarPlay, que l'iPhone redessine plus étroit. N'importe quelle
  app CarPlay fonctionne à côté. La limite entre les deux se déplace au doigt.

## Limites

- Les icônes d'apps récentes dans la barre sont dessinées par l'iPhone. Spotify ne peut pas y apparaître.
- L'écran partagé propre à CarPlay (carte et widgets) n'accepte que des apps de l'iPhone.
- La police est Inter : celle d'Apple ne peut pas être distribuée avec une autre app.
- Un appel ou Siri ferme l'écran Spotify plein écran pour laisser voir CarPlay. Les autres bandeaux de CarPlay, comme un
  message ou une consigne de navigation, restent cachés derrière lui. En partage d'écran, ils restent visibles.
