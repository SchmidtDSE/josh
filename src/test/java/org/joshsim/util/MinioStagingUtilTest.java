/**
 * Tests for MinioStagingUtil.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


/**
 * Unit tests for {@link MinioStagingUtil}, focused on the {@code .josh-staged.json}
 * sentinel skip and the "no data files" guard.
 */
public class MinioStagingUtilTest {

  private MinioHandler minio;
  private OutputOptions output;

  @TempDir
  File tempDir;

  @BeforeEach
  void setUp() {
    minio = mock(MinioHandler.class);
    output = mock(OutputOptions.class);
  }

  private void stubDownload(String relativePath, String contents) throws Exception {
    doAnswer(inv -> {
      File dest = inv.getArgument(1);
      Files.writeString(dest.toPath(), contents);
      return null;
    }).when(minio).downloadFile(eq(relativePath), any(File.class));
  }

  @Test
  void skipsSentinelAtPrefixRoot() throws Exception {
    when(minio.listObjects(anyString())).thenReturn(List.of(
        "batch-jobs/foo/inputs/a.txt",
        "batch-jobs/foo/inputs/.josh-staged.json"
    ));
    stubDownload("batch-jobs/foo/inputs/a.txt", "hello");

    int downloaded = MinioStagingUtil.stageFromMinio(
        minio, "batch-jobs/foo/inputs/", tempDir, output);

    assertEquals(1, downloaded);
    assertTrue(new File(tempDir, "a.txt").exists());
    assertFalse(new File(tempDir, ".josh-staged.json").exists());
    verify(minio, never()).downloadFile(eq("batch-jobs/foo/inputs/.josh-staged.json"),
        any(File.class));
  }

  @Test
  void skipsNestedSentinelFiles() throws Exception {
    when(minio.listObjects(anyString())).thenReturn(List.of(
        "batch-jobs/foo/inputs/.josh-staged.json",
        "batch-jobs/foo/inputs/sub/.josh-staged.json",
        "batch-jobs/foo/inputs/sub/data.csv"
    ));
    stubDownload("batch-jobs/foo/inputs/sub/data.csv", "x,y");

    int downloaded = MinioStagingUtil.stageFromMinio(
        minio, "batch-jobs/foo/inputs/", tempDir, output);

    assertEquals(1, downloaded);
    assertTrue(new File(new File(tempDir, "sub"), "data.csv").exists());
    assertFalse(new File(tempDir, ".josh-staged.json").exists());
    assertFalse(new File(new File(tempDir, "sub"), ".josh-staged.json").exists());
  }

  @Test
  void skipsReplicateCompletionMarkers() throws Exception {
    when(minio.listObjects(anyString())).thenReturn(List.of(
        "batch-jobs/foo/inputs/sim.josh",
        "batch-jobs/foo/inputs/.josh-replicates/job-1/0.complete.json",
        "batch-jobs/foo/inputs/.josh-replicates/job-1/1.error.json"
    ));
    stubDownload("batch-jobs/foo/inputs/sim.josh", "start simulation Main end simulation");

    int downloaded = MinioStagingUtil.stageFromMinio(
        minio, "batch-jobs/foo/inputs/", tempDir, output);

    assertEquals(1, downloaded);
    assertFalse(new File(tempDir, ".josh-replicates").exists());
    verify(minio, never()).downloadFile(
        eq("batch-jobs/foo/inputs/.josh-replicates/job-1/0.complete.json"), any(File.class));
  }

  @Test
  void throwsWhenPrefixContainsOnlySentinel() throws Exception {
    when(minio.listObjects(anyString())).thenReturn(List.of(
        "batch-jobs/foo/inputs/.josh-staged.json"
    ));

    IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
        () -> MinioStagingUtil.stageFromMinio(minio, "batch-jobs/foo/inputs/", tempDir, output));
    assertTrue(ex.getMessage().contains("No input objects"));
  }

  @Test
  void throwsWhenPrefixIsEmpty() throws Exception {
    when(minio.listObjects(anyString())).thenReturn(List.of());

    assertThrows(IllegalArgumentException.class,
        () -> MinioStagingUtil.stageFromMinio(minio, "empty/", tempDir, output));
  }

  @Test
  void mergesDataAndRunPrefixesIntoOneWorkDir() throws Exception {
    when(minio.listObjects("shared/data-v3/")).thenReturn(List.of(
        "shared/data-v3/.josh-staged.json",
        "shared/data-v3/data/cover.jshd",
        "shared/data-v3/data/climate.jshdz"
    ));
    when(minio.listObjects("runs/abc/")).thenReturn(List.of(
        "runs/abc/.josh-staged.json",
        "runs/abc/sim.josh",
        "runs/abc/config.jshc"
    ));
    stubDownload("shared/data-v3/data/cover.jshd", "cover");
    stubDownload("shared/data-v3/data/climate.jshdz", "climate");
    stubDownload("runs/abc/sim.josh", "start simulation Main end simulation");
    stubDownload("runs/abc/config.jshc", "x = 1");

    int downloaded = MinioStagingUtil.stageFromMinio(
        minio, List.of("shared/data-v3", "runs/abc/"), tempDir, output);

    // Each prefix lands at paths relative to itself, so the run's .josh finds data/cover.jshd.
    assertEquals(4, downloaded);
    assertEquals("cover", Files.readString(tempDir.toPath().resolve("data/cover.jshd")));
    assertEquals("climate", Files.readString(tempDir.toPath().resolve("data/climate.jshdz")));
    assertTrue(new File(tempDir, "sim.josh").exists());
    assertTrue(new File(tempDir, "config.jshc").exists());
    assertFalse(new File(tempDir, ".josh-staged.json").exists());
  }

  @Test
  void skipsMarkersUnderEveryPrefixWithoutClashing() throws Exception {
    when(minio.listObjects("shared/data-v3/")).thenReturn(List.of(
        "shared/data-v3/data/cover.jshd",
        "shared/data-v3/.josh-replicates/job-1/0.complete.json"
    ));
    when(minio.listObjects("runs/abc/")).thenReturn(List.of(
        "runs/abc/sim.josh",
        "runs/abc/.josh-replicates/job-1/0.complete.json"
    ));
    stubDownload("shared/data-v3/data/cover.jshd", "cover");
    stubDownload("runs/abc/sim.josh", "start simulation Main end simulation");

    int downloaded = MinioStagingUtil.stageFromMinio(
        minio, List.of("shared/data-v3/", "runs/abc/"), tempDir, output);

    assertEquals(2, downloaded);
    assertFalse(new File(tempDir, ".josh-replicates").exists());
  }

  @Test
  void throwsOnClashBetweenPrefixesBeforeDownloadingAnything() throws Exception {
    when(minio.listObjects("shared/data-v3/")).thenReturn(List.of(
        "shared/data-v3/data/cover.jshd"
    ));
    when(minio.listObjects("runs/abc/")).thenReturn(List.of(
        "runs/abc/sim.josh",
        "runs/abc/data/cover.jshd"
    ));

    IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
        () -> MinioStagingUtil.stageFromMinio(
            minio, List.of("shared/data-v3/", "runs/abc/"), tempDir, output));

    assertTrue(ex.getMessage().contains("data/cover.jshd"), ex.getMessage());
    assertTrue(ex.getMessage().contains("shared/data-v3/"), ex.getMessage());
    assertTrue(ex.getMessage().contains("runs/abc/"), ex.getMessage());
    verify(minio, never()).downloadFile(anyString(), any(File.class));
  }

  @Test
  void throwsWhenOneOfSeveralPrefixesIsEmpty() throws Exception {
    // A mistyped data prefix should fail loudly rather than run without its data.
    when(minio.listObjects("shared/typo/")).thenReturn(List.of());
    when(minio.listObjects("runs/abc/")).thenReturn(List.of("runs/abc/sim.josh"));

    IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
        () -> MinioStagingUtil.stageFromMinio(
            minio, List.of("shared/typo/", "runs/abc/"), tempDir, output));

    assertTrue(ex.getMessage().contains("shared/typo/"), ex.getMessage());
    verify(minio, never()).downloadFile(anyString(), any(File.class));
  }

  @Test
  void throwsOnOverlappingPrefixesWithoutListing() throws Exception {
    assertThrows(IllegalArgumentException.class,
        () -> MinioStagingUtil.stageFromMinio(
            minio, List.of("sweeps/s1/", "sweeps/s1/jobs/abc/"), tempDir, output));
    verify(minio, never()).listObjects(anyString());
  }

  @Test
  void requireDisjointPrefixes_acceptsSiblings() {
    MinioStagingUtil.requireDisjointPrefixes(
        List.of("shared/data/", "shared/data-v3/", "runs/abc/"));
  }

  @Test
  void requireDisjointPrefixes_rejectsDuplicateAfterNormalizing() {
    IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
        () -> MinioStagingUtil.requireDisjointPrefixes(List.of("runs/abc", "runs/abc/")));
    assertTrue(ex.getMessage().contains("more than once"), ex.getMessage());
  }

  @Test
  void requireDisjointPrefixes_rejectsNestedPrefixes() {
    IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
        () -> MinioStagingUtil.requireDisjointPrefixes(
            List.of("runs/abc/inputs/", "runs/abc/")));
    assertTrue(ex.getMessage().contains("nested"), ex.getMessage());
  }
}
