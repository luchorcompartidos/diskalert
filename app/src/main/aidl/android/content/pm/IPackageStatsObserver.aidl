package android.content.pm;

import android.content.pm.PackageStats;

// Interfaz oculta de Android: se usa solo en Android 5 a 7.1 para medir el tamaño de cada app
// (desde Android 8 se usa StorageStatsManager). Ver Medidor.tamViejo.
oneway interface IPackageStatsObserver {
    void onGetStatsCompleted(in PackageStats pStats, boolean succeeded);
}
