package io.github.vadimbabich.workspace.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.NullMarked;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;

/**
 * Records each test context a JVM creates as one line, so the context budget can be checked across forked JVMs.
 * Identity hashes are stripped, so equal configurations give equal lines in every JVM.
 */
@NullMarked
public final class ContextConfigurationRecorder implements ContextCustomizerFactory {

  public static final Path RECORD_DIRECTORY = Path.of("target", "context-configurations");

  private static final Pattern IDENTITY_HASH = Pattern.compile("@[0-9a-f]+|/0x[0-9a-f]+");

  @Override
  public ContextCustomizer createContextCustomizer(
      Class<?> testClass, List<ContextConfigurationAttributes> configurationAttributes) {
    return new Recording();
  }

  private static String describe(MergedContextConfiguration configuration) {
    List<String> customizers = customizerDescriptionsOf(configuration);
    List<String> initializers = initializerNamesOf(configuration);

    String description = configuration.getClass().getName()
        + " classes=" + Arrays.stream(configuration.getClasses()).map(Class::getName).toList()
        + " locations=" + Arrays.toString(configuration.getLocations())
        + " profiles=" + Arrays.toString(configuration.getActiveProfiles())
        + " propertySources=" + configuration.getPropertySourceDescriptors()
        + " properties=" + Arrays.toString(configuration.getPropertySourceProperties())
        + " customizers=" + customizers
        + " initializers=" + initializers
        + " loader=" + configuration.getContextLoader().getClass().getName();

    MergedContextConfiguration parent = configuration.getParent();

    if (parent == null) {
      return description;
    }

    return description + " parent=[" + describe(parent) + "]";
  }

  private static List<String> customizerDescriptionsOf(MergedContextConfiguration configuration) {
    List<String> customizerDescriptions = new ArrayList<>();

    for (ContextCustomizer customizer : configuration.getContextCustomizers()) {
      customizerDescriptions.add(withoutIdentityHashes(customizer.toString()));
    }

    customizerDescriptions.sort(Comparator.naturalOrder());

    return customizerDescriptions;
  }

  private static List<String> initializerNamesOf(MergedContextConfiguration configuration) {
    List<String> initializerNames = new ArrayList<>();

    for (Class<?> initializer : configuration.getContextInitializerClasses()) {
      initializerNames.add(initializer.getName());
    }

    initializerNames.sort(Comparator.naturalOrder());

    return initializerNames;
  }

  private static String withoutIdentityHashes(String text) {
    return IDENTITY_HASH.matcher(text).replaceAll("");
  }

  private static void appendToRecordFile(String configurationLine) {
    Path recordFile = RECORD_DIRECTORY.resolve(ManagementFactory.getRuntimeMXBean().getPid() + ".txt");

    try {
      Files.createDirectories(RECORD_DIRECTORY);
      Files.writeString(recordFile, configurationLine + System.lineSeparator(),
          StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (IOException failure) {
      throw new UncheckedIOException("the context configuration could not be recorded in " + recordFile, failure);
    }
  }

  // All instances are equal, so the recorder joins every cache key alike and never splits the cache.
  private record Recording() implements ContextCustomizer {

    @Override
    public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration configuration) {
      appendToRecordFile(describe(configuration));
    }
  }
}
