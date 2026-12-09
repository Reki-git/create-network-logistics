package dev.createnetworklogistics;

import com.ibm.icu.text.Transliterator;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;

final class TerminalStock {
    enum Sort { NAME, COUNT, MOD, TAGS }

    record Entry(NetworkMenu.Row row, String name, String modName, ResourceLocation id, List<ResourceLocation> tags) {}

    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern MARK = Pattern.compile("\\p{M}");
    private static final Pattern WORD_END = Pattern.compile("[^a-z0-9]+");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern ARGUMENT = Pattern.compile("%(?:(\\d{1,3})\\$)?([%s])");
    private static final String SORT_SETTING = "CreateNetworkLogisticsTerminalSort";
    private static final String SORT_DESCENDING = "CreateNetworkLogisticsTerminalSortDescending";

    private record SearchName(String text, String pinyin, String initials) {
        boolean matches(String term) {
            String latin = term.replace('v', 'u');
            return text.contains(term) || pinyin.contains(latin) || initials.contains(latin);
        }
    }

    private static final class Chinese {
        static final ThreadLocal<Transliterator> LATIN = ThreadLocal.withInitial(() -> Transliterator.getInstance("Han-Latin"));
    }

    static Entry entry(NetworkMenu.Row row, Map<String, String> translations, Consumer<String> missing) {
        boolean fluid = !row.fluid().isEmpty();
        Component name = fluid ? row.fluid().getHoverName() : row.stack().getHoverName();
        ResourceLocation id = fluid ? BuiltInRegistries.FLUID.getKey(row.fluid().getFluid())
                : BuiltInRegistries.ITEM.getKey(row.stack().getItem());
        var tags = fluid ? row.fluid().getTags().map(tag -> tag.location()).sorted().toList()
                : row.stack().getTags().map(tag -> tag.location()).sorted().toList();
        String mod = ModList.get().getModContainerById(id.getNamespace())
                .map(container -> container.getModInfo().getDisplayName()).orElse(id.getNamespace());
        return new Entry(row, translate(name, translations, missing), lower(mod), id, tags);
    }

    static String translate(Component name, Map<String, String> translations, Consumer<String> missing) {
        StringBuilder text = new StringBuilder();
        if (name.getContents() instanceof TranslatableContents translatable) {
            String key = translatable.getKey();
            String pattern = translations.get(key);
            if (pattern == null || pattern.isEmpty()) {
                if (pattern == null) {
                    missing.accept(key);
                }
                pattern = net.minecraft.locale.Language.getInstance().getOrDefault(key,
                        translatable.getFallback() == null ? key : translatable.getFallback());
            }
            Object[] args = translatable.getArgs();
            if (args.length == 0) {
                text.append(pattern);
            } else {
                Object[] localized = new Object[args.length];
                for (int i = 0; i < args.length; i++) {
                    localized[i] = args[i] instanceof Component part ? translate(part, translations, missing) : args[i];
                }
                Matcher matcher = ARGUMENT.matcher(pattern);
                int implicit = 0;
                while (matcher.find()) {
                    String value = "%";
                    if ("s".equals(matcher.group(2))) {
                        int index = matcher.group(1) == null ? implicit++ : Integer.parseInt(matcher.group(1)) - 1;
                        value = index >= 0 && index < localized.length ? String.valueOf(localized[index]) : matcher.group();
                    }
                    matcher.appendReplacement(text, Matcher.quoteReplacement(value));
                }
                matcher.appendTail(text);
            }
        } else {
            name.getContents().visit(part -> { text.append(part); return java.util.Optional.empty(); });
        }
        for (Component sibling : name.getSiblings()) {
            text.append(translate(sibling, translations, missing));
        }
        return text.toString();
    }

    static List<NetworkMenu.Row> arrange(List<Entry> entries, Search query, Sort sort, boolean descending) {
        Comparator<Entry> name = Comparator.comparing(entry -> lower(entry.name));
        Comparator<Entry> order = switch (sort) {
            case NAME -> name;
            case COUNT -> Comparator.<Entry, Boolean>comparing(entry -> entry.row.infinite())
                    .thenComparingLong(entry -> entry.row.count());
            case MOD -> Comparator.comparing((Entry entry) -> entry.id.getNamespace()).thenComparing(name);
            case TAGS -> Comparator.comparing(Entry::tags, TerminalStock::compareTags);
        };
        if (descending) {
            order = order.reversed();
        }
        return entries.stream().filter(query::matches).sorted(order.thenComparing(Entry::id).thenComparing(name))
                .map(Entry::row).toList();
    }

    private static int compareTags(List<ResourceLocation> first, List<ResourceLocation> second) {
        int size = Integer.compare(first.size(), second.size());
        if (size != 0) {
            return size;
        }
        for (int i = 0; i < first.size(); i++) {
            int result = first.get(i).compareTo(second.get(i));
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    static final class Search {
        private List<String> terms = List.of();
        private final Map<String, SearchName> names = new HashMap<>();

        void setQuery(String query) {
            this.terms = query.isBlank() ? List.of() : List.of(SPACE.split(lower(query.strip())));
        }

        boolean matches(Entry entry) {
            if (terms.isEmpty()) {
                return true;
            }
            return matches(entry.name, entry.row.label(), entry.id, entry.modName, entry.tags);
        }

        boolean matches(String name, String original, ResourceLocation id, String mod, List<ResourceLocation> tags) {
            for (String term : terms) {
                String value = term.substring(1);
                boolean match = switch (term.charAt(0)) {
                    case '@' -> id.getNamespace().contains(value) || name(mod).matches(value);
                    case '$' -> tags.stream().anyMatch(tag -> tag.toString().contains(value));
                    case '&' -> id.toString().contains(value);
                    default -> name(name).matches(term) || lower(original).contains(term) || id.toString().contains(term);
                };
                if (!match) {
                    return false;
                }
            }
            return true;
        }

        private SearchName name(String value) {
            if (names.size() >= 8192) {
                names.clear();
            }
            return names.computeIfAbsent(value, TerminalStock::indexName);
        }
    }

    private static SearchName indexName(String value) {
        String text = lower(value);
        if (!HAN.matcher(text).find()) {
            return new SearchName(text, "", "");
        }
        String latin = Chinese.LATIN.get().transliterate(text);
        latin = MARK.matcher(Normalizer.normalize(latin, Normalizer.Form.NFD)).replaceAll("");
        StringBuilder full = new StringBuilder();
        StringBuilder initials = new StringBuilder();
        for (String syllable : WORD_END.split(lower(latin))) {
            if (!syllable.isEmpty()) {
                full.append(syllable);
                initials.append(syllable.charAt(0));
            }
        }
        return new SearchName(text, full.toString(), initials.toString());
    }

    static Sort savedSort(net.minecraft.server.level.ServerPlayer player) {
        String value = player.getPersistentData().getString(SORT_SETTING);
        for (Sort sort : Sort.values()) {
            if (sort.name().equals(value)) {
                return sort;
            }
        }
        return Sort.NAME;
    }

    static boolean savedDescending(net.minecraft.server.level.ServerPlayer player) {
        return player.getPersistentData().getBoolean(SORT_DESCENDING);
    }

    static void saveSort(net.minecraft.server.level.ServerPlayer player, Sort sort, boolean descending) {
        player.getPersistentData().putString(SORT_SETTING, sort.name());
        player.getPersistentData().putBoolean(SORT_DESCENDING, descending);
    }

    private static String lower(String text) { return text.toLowerCase(Locale.ROOT); }

    private TerminalStock() {}
}
