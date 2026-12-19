# BrightnessMinMax

Malá aplikace: automatický jas podle světelného senzoru, který nikdy nejde pod nastavené minimum.

## Sestavení APK přes GitHub (zdarma, bez instalace čehokoli)
1. Na github.com si vytvořte nový repozitář (např. BrightnessMinMax).
2. Nahrajte do něj celý obsah této složky (včetně skryté složky .github).
3. Otevřete záložku Actions, počkejte na dokončení běhu "Build APK" (zhruba 3-5 minut).
4. Klikněte na dokončený běh a dole v části Artifacts stáhněte BrightnessMinMax-apk.
5. Rozbalte ZIP, přeneste app-debug.apk do telefonu a nainstalujte (povolte instalaci z neznámých zdrojů).

## Sestavení v Android Studiu
Otevřete složku jako projekt a zvolte Build > Build APK(s).

## Použití v telefonu
1. Zapněte přepínač, aplikace vás pošle povolit "Úpravu systémových nastavení".
2. Nastavte minimální (a případně maximální) jas.
3. Nastavení > Aplikace > BrightnessMinMax > Spořič baterie: "Bez omezení" a povolit automatické spuštění (Xiaomi jinak službu na pozadí ukončí).
4. Po restartu se aplikace spustí sama (na Xiaomi musí mít povolené automatické spouštění).
