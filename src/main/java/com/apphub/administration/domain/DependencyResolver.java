package com.apphub.administration.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Grafo de dependencias entre despliegues {@code app:env}. Orden topológico por niveles (dependencias primero). */
public final class DependencyResolver {
    private final Map<String, List<Catalog.DependencyRef>> dependencies = new HashMap<>();

    public DependencyResolver(Collection<Catalog.AppDef> apps) {
        for (Catalog.AppDef app : apps) {
            for (String environment : List.of("pre", "pro")) {
                List<Catalog.DependencyRef> refs = app.dependsOn().stream().filter(ref -> ref.environment().equals(environment)).toList();
                if (app.deployments().stream().anyMatch(d -> d.environment().equals(environment)) || !refs.isEmpty()) {
                    dependencies.put(app.id() + ":" + environment, refs);
                }
            }
        }
    }

    public List<Catalog.DependencyRef> direct(String id) { return dependencies.getOrDefault(id, List.of()); }

    /** Dependencias transitivas (sin incluir el propio nodo). */
    public List<Catalog.DependencyRef> transitive(String id) {
        Map<String, Catalog.DependencyRef> found = new java.util.LinkedHashMap<>();
        collect(id, found, new HashSet<>());
        return List.copyOf(found.values());
    }

    private void collect(String id, Map<String, Catalog.DependencyRef> found, Set<String> visiting) {
        if (!visiting.add(id)) throw AdministrationException.conflict("Dependencia circular en el catálogo: " + id);
        for (Catalog.DependencyRef ref : direct(id)) {
            String key = ref.app() + ":" + ref.environment();
            found.putIfAbsent(key, ref);
            collect(key, found, visiting);
        }
        visiting.remove(id);
    }

    /** Despliegues que dependen (directa o transitivamente) del indicado. */
    public List<Catalog.DependencyRef> dependents(String id) {
        List<Catalog.DependencyRef> result = new ArrayList<>();
        for (String candidate : new TreeSet<>(dependencies.keySet())) {
            if (candidate.equals(id)) continue;
            List<Catalog.DependencyRef> all = transitive(candidate);
            for (Catalog.DependencyRef ref : all) {
                if ((ref.app() + ":" + ref.environment()).equals(id)) {
                    String[] parts = candidate.split(":");
                    boolean required = direct(candidate).stream().filter(r -> (r.app() + ":" + r.environment()).equals(id))
                        .map(Catalog.DependencyRef::required).findFirst().orElse(true);
                    result.add(new Catalog.DependencyRef(parts[0], parts[1], required));
                    break;
                }
            }
        }
        return result;
    }

    /** Orden de arranque por niveles restringido a {@code ids}; los miembros de un nivel son independientes. */
    public List<List<String>> startOrder(Collection<String> ids) {
        Set<String> subset = new LinkedHashSet<>(ids);
        Map<String, Integer> levels = new HashMap<>();
        for (String id : subset) level(id, subset, levels, new HashSet<>());
        int max = levels.values().stream().mapToInt(Integer::intValue).max().orElse(-1);
        List<List<String>> order = new ArrayList<>();
        for (int level = 0; level <= max; level++) {
            final int current = level;
            order.add(subset.stream().filter(id -> levels.get(id) == current).sorted(Comparator.naturalOrder()).toList());
        }
        return order;
    }

    public List<List<String>> stopOrder(Collection<String> ids) {
        List<List<String>> order = new ArrayList<>(startOrder(ids));
        java.util.Collections.reverse(order);
        return order;
    }

    /** Nodo y sus dependencias transitivas, en orden de arranque. */
    public List<List<String>> startOrderWithDependencies(String id) {
        Set<String> ids = new LinkedHashSet<>();
        ids.add(id);
        transitive(id).forEach(ref -> ids.add(ref.app() + ":" + ref.environment()));
        return startOrder(ids);
    }

    private int level(String id, Set<String> subset, Map<String, Integer> levels, Set<String> visiting) {
        Integer known = levels.get(id);
        if (known != null) return known;
        if (!visiting.add(id)) throw AdministrationException.conflict("Dependencia circular en el catálogo: " + id);
        int level = 0;
        for (Catalog.DependencyRef ref : direct(id)) {
            String key = ref.app() + ":" + ref.environment();
            if (subset.contains(key)) level = Math.max(level, level(key, subset, levels, visiting) + 1);
            else level = Math.max(level, subLevel(key, subset, levels, visiting));
        }
        visiting.remove(id);
        levels.put(id, level);
        return level;
    }

    /** Una dependencia fuera del subconjunto puede arrastrar nodos del subconjunto transitivamente. */
    private int subLevel(String id, Set<String> subset, Map<String, Integer> levels, Set<String> visiting) {
        int level = 0;
        if (!visiting.add(id)) throw AdministrationException.conflict("Dependencia circular en el catálogo: " + id);
        for (Catalog.DependencyRef ref : direct(id)) {
            String key = ref.app() + ":" + ref.environment();
            if (subset.contains(key)) level = Math.max(level, level(key, subset, levels, visiting) + 1);
            else level = Math.max(level, subLevel(key, subset, levels, visiting));
        }
        visiting.remove(id);
        return level;
    }
}
