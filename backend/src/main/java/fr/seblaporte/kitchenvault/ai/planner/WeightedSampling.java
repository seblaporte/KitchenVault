package fr.seblaporte.kitchenvault.ai.planner;

import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.random.RandomGenerator;

/**
 * Tirage aléatoire pondéré sans remise (Efraimidis–Spirakis) : chaque élément reçoit la clé
 * {@code -ln(u) / poids} et on garde les plus petites. La probabilité d'être tiré est
 * proportionnelle au poids, en une seule passe ; l'ordre renvoyé est celui du tirage.
 */
public final class WeightedSampling {

    private WeightedSampling() {}

    public static <T> List<T> sample(List<T> items, Function<T, Double> weight, int count, RandomGenerator random) {
        if (items.isEmpty() || count <= 0) {
            return List.of();
        }
        record Keyed<T>(T item, double key) {}
        return items.stream()
                .map(item -> new Keyed<>(item, -Math.log(1.0 - random.nextDouble()) / weight.apply(item)))
                .sorted(Comparator.comparingDouble(Keyed::key))
                .limit(count)
                .map(Keyed::item)
                .toList();
    }
}
