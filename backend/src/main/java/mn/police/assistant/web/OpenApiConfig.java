package mn.police.assistant.web;

import com.fasterxml.jackson.databind.JavaType;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverter;
import io.swagger.v3.core.converter.ModelConverterContext;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Makes the API description say what the JSON really holds, so the sites'
 * generated TypeScript types are exact.
 *
 * <p>Our DTOs are records, and Jackson writes every record component, null
 * included. So in a response every field is present (required), and a field
 * is nullable unless its Java type is primitive. In a request the sites may
 * leave a nullable field out, so there only primitives are required.
 *
 * <p>Only used where springdoc serves /v3/api-docs (profile local, and
 * OpenApiSpecTest, which writes api/openapi.json).
 */
@Configuration
public class OpenApiConfig {

    private static final String OUR_PACKAGE = "mn.police.assistant";

    @Bean
    ModelConverter recordComponentsArePresent() {
        return new ModelConverter() {
            @Override
            public Schema<?> resolve(AnnotatedType type, ModelConverterContext context,
                                     Iterator<ModelConverter> chain) {
                Schema<?> resolved = chain.hasNext() ? chain.next().resolve(type, context, chain) : null;
                if (resolved == null || type.getType() == null) return resolved;
                JavaType javaType = Json.mapper().constructType(type.getType());
                Class<?> raw = javaType.getRawClass();
                if (!raw.isRecord() || !raw.getPackageName().startsWith(OUR_PACKAGE)) return resolved;

                Schema<?> model = resolved;
                if (resolved.get$ref() != null) {
                    String ref = resolved.get$ref();
                    model = context.getDefinedModels().get(ref.substring(ref.lastIndexOf('/') + 1));
                }
                if (model == null || model.getProperties() == null) return resolved;
                for (RecordComponent c : raw.getRecordComponents()) {
                    if (!model.getProperties().containsKey(c.getName())) continue;
                    if (model.getRequired() == null || !model.getRequired().contains(c.getName())) {
                        model.addRequiredItem(c.getName());
                    }
                    if (!c.getType().isPrimitive()) allowNull(model.getProperties(), c.getName());
                }
                return resolved;
            }
        };
    }

    /** OpenAPI 3.1: null is one more JSON type ({@code type: [string, null]}). */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static void allowNull(Map<String, Schema> properties, String name) {
        Schema<?> p = properties.get(name);
        if (p.get$ref() != null) {
            properties.put(name, new JsonSchema().oneOf(List.of(
                    new JsonSchema().$ref(p.get$ref()), new JsonSchema().typesItem("null"))));
        } else if (p.getTypes() != null && !p.getTypes().isEmpty()) {
            p.addType("null");
        } else if (p.getType() != null) {
            p.setTypes(new LinkedHashSet<>(List.of(p.getType(), "null")));
        }
    }

    static boolean nullable(Schema<?> p) {
        if (p == null) return false;
        if (p.getTypes() != null && p.getTypes().contains("null")) return true;
        return p.getOneOf() != null && p.getOneOf().stream()
                .anyMatch(o -> o.getTypes() != null && o.getTypes().contains("null"));
    }

    @Bean
    OpenApiCustomizer requestFieldsMayBeLeftOut() {
        return api -> {
            if (api.getPaths() == null || api.getComponents() == null
                    || api.getComponents().getSchemas() == null) return;
            Set<String> requestSchemas = api.getPaths().values().stream()
                    .flatMap(item -> item.readOperations().stream())
                    .map(Operation::getRequestBody)
                    .filter(Objects::nonNull)
                    .map(RequestBody::getContent)
                    .filter(Objects::nonNull)
                    .flatMap(content -> content.values().stream())
                    .map(MediaType::getSchema)
                    .filter(s -> s != null && s.get$ref() != null)
                    .map(s -> s.get$ref().substring(s.get$ref().lastIndexOf('/') + 1))
                    .collect(Collectors.toSet());
            for (String name : requestSchemas) {
                Schema<?> model = api.getComponents().getSchemas().get(name);
                if (model == null || model.getRequired() == null || model.getProperties() == null) continue;
                Map<String, Schema> props = model.getProperties();
                List<String> required = new ArrayList<>(model.getRequired());
                required.removeIf(p -> nullable(props.get(p)));
                model.setRequired(required.isEmpty() ? null : required);
            }
        };
    }
}
