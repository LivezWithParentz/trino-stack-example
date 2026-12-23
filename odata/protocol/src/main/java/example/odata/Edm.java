package example.odata;

import org.w3c.dom.Element;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class Edm
{
    private static final String EDM = "http://docs.oasis-open.org/odata/ns/edm";

    private Edm() {}

    public record Field(String source, String type, int precision, int scale, Boolean nullable)
    {
        public Field
        {
            Settings.requireField(source);
            if (type == null || (type.equals("Edm.Decimal") &&
                    (precision < 1 || precision > 38 || scale < 0 || scale > precision))) {
                throw new IllegalArgumentException("OData decimal requires fixed precision and scale within Trino bounds");
            }
        }

        public boolean allowsNull()
        {
            return nullable == null || nullable;
        }
    }

    public record Entity(String source, Map<String, Field> columns)
    {
        public Entity
        {
            Settings.requireField(source);
            if (columns.isEmpty() || columns.values().stream().map(Field::source).distinct().count() != columns.size()) {
                throw new IllegalArgumentException("OData entity must have distinct mapped properties");
            }
            columns = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(columns));
        }
    }

    public static String sqlName(String name)
    {
        Settings.requireField(name);
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    public static Map<String, Entity> discover(byte[] xml, Settings settings)
    {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
            var document = builder.parse(new ByteArrayInputStream(xml));
            var types = new LinkedHashMap<String, Element>();
            var elements = document.getElementsByTagNameNS(EDM, "EntityType");
            for (int i = 0; i < elements.getLength(); i++) {
                Element type = (Element) elements.item(i);
                Element schema = (Element) type.getParentNode();
                putUnique(types, schema.getAttribute("Namespace") + "." + type.getAttribute("Name"), type);
                if (schema.hasAttribute("Alias") && !schema.getAttribute("Alias").equals(schema.getAttribute("Namespace"))) {
                    putUnique(types, schema.getAttribute("Alias") + "." + type.getAttribute("Name"), type);
                }
            }
            var sources = new LinkedHashMap<String, Element>();
            var sets = document.getElementsByTagNameNS(EDM, "EntitySet");
            for (int i = 0; i < sets.getLength(); i++) {
                Element set = (Element) sets.item(i);
                putUnique(sources, set.getAttribute("Name"), set);
            }

            var tables = new LinkedHashMap<String, Entity>();
            if (settings.mode().equals("automatic")) {
                sources.keySet().forEach(source -> putUnique(tables, sqlName(source), entity(types, sources, source)));
            }
            else {
                settings.entities().forEach((name, mapping) ->
                        tables.put(name, entity(types, sources, mapping.source(), mapping.fields())));
            }
            if (tables.isEmpty()) {
                throw new IllegalArgumentException("OData metadata contains no entity sets");
            }
            return Map.copyOf(tables);
        }
        catch (javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException | java.io.IOException failure) {
            throw new IllegalArgumentException("Invalid or unsafe OData EDMX");
        }
    }

    private static Entity entity(Map<String, Element> types, Map<String, Element> sources, String source)
    {
        return entity(types, sources, source, Map.of());
    }

    private static Entity entity(Map<String, Element> types, Map<String, Element> sources,
            String source, Map<String, Field> overrides)
    {
        Element set = sources.get(source);
        Element type = set == null ? null : types.get(set.getAttribute("EntityType"));
        if (type == null || type.hasAttribute("BaseType")) {
            throw new IllegalArgumentException("Missing or inherited OData entity type for " + source);
        }
        var properties = type.getElementsByTagNameNS(EDM, "Property");
        var columns = new LinkedHashMap<String, Field>();
        var bySource = new LinkedHashMap<String, Element>();
        for (int i = 0; i < properties.getLength(); i++) {
            Element property = (Element) properties.item(i);
            putUnique(bySource, property.getAttribute("Name"), property);
        }
        if (overrides.isEmpty()) {
            bySource.forEach((name, property) -> putUnique(columns, sqlName(name), field(property, null)));
        }
        else {
            overrides.forEach((name, expected) -> {
                Element property = bySource.get(expected.source());
                if (property == null || !expected.type().equals(property.getAttribute("Type"))) {
                    throw new IllegalArgumentException("Configured OData field is missing or has changed type");
                }
                columns.put(name, field(property, expected));
            });
        }
        return new Entity(source, columns);
    }

    private static Field field(Element property, Field expected)
    {
        String type = property.getAttribute("Type");
        int precision = property.hasAttribute("Precision") ? Integer.parseInt(property.getAttribute("Precision"))
                : expected == null ? 0 : expected.precision();
        int scale = expected == null ? 0 : expected.scale();
        if (type.equals("Edm.Decimal") && property.hasAttribute("Scale") && !property.getAttribute("Scale").equals("variable")) {
            scale = Integer.parseInt(property.getAttribute("Scale"));
        }
        if (type.equals("Edm.Decimal") && property.getAttribute("Scale").equals("variable") && expected == null) {
            throw new IllegalArgumentException("Variable OData decimal scale requires a configured precision and scale");
        }
        return new Field(property.getAttribute("Name"), type, precision, scale,
                !"false".equals(property.getAttribute("Nullable")));
    }

    private static <T> void putUnique(Map<String, T> map, String key, T value)
    {
        if (map.putIfAbsent(key, value) != null) {
            throw new IllegalArgumentException("OData metadata identifier collision: " + key);
        }
    }
}
