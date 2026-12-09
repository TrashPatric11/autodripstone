# AutoDripstone z klapa (Fabric 1.21.4, kompatybilny z Sodium)

Budowanie:
    gradle wrapper --gradle-version 8.12
    ./gradlew build
Plik: build/libs/autodripstone-1.0.0.jar -> .minecraft/mods (obok Fabric API i Sodium).

Na hotbarze musisz miec: pointed dripstone + drewniana klape (zelazna nie dziala).
Klawisz C wlacza/wylacza. Klapa jest stawiana przy scianie nad celem,
wiec w otwartym polu bez scian mod nic nie zrobi.

Bez instalowania Javy: wrzuc projekt na GitHub (nowe repo), wejdz w Actions ->
build -> pobierz artefakt "autodripstone-jar" (to gotowy .jar).
