# TEST_REGISTRY.md — labelled test registry (generated)

Purpose: the single source of truth labelling every test class for ScanWhirl 1.4 Muse (charter rule 4 / IDEAS G6; scheme per R4 §6). One row per inventory class from `tools/ci/test_inventory.py`, plus rows for the zero-test support files and the out-of-floor atlas/corpus files. Coverage of behaviour must not shrink silently: MERGE/DROP-CANDIDATE verdicts below are candidates only (R4 §4), gated by phase.

Regenerate (do not edit by hand): `python tools/ci/gen_test_registry.py` from the repo root (deterministic — a re-run at the same commit is byte-identical). Floor at generation commit `49084530`: **755 classes / 4297 @Test** (the scanner expands inherited tests: own + inherited re-executions). Regeneration after test changes updates every count below from the sources.

Counts summary (inventory classes only; methods = expanded @Test):

| Kind | Classes | @Test (expanded) |
|---|---:|---:|
| BEHAVIOR | 588 | 3571 |
| REGRESSION | 110 | 520 |
| VISUAL-GATE | 39 | 129 |
| PROBE-LEGACY | 17 | 72 |
| PROBE | 1 | 5 |
| **Total (floor)** | **755** | **4297** |

Rows in table: 755 inventory + 28 SUPPORT + 2 atlas/corpus = **785 rows**. Verdicts: DROP-CANDIDATE 4, KEEP 729, MERGE 52. Classification is heuristic per R4 §0/§7.1 (mixed classes carry secondary tags in Notes; Screen/Area and Round are documented heuristics — Round is `(inferred)` unless the KDoc states the token; KEEP phase: shell/settings=2, viewer=3, stamp=4, ocr=5, else 1).

Areas (all rows): atlas 1, backup 18, corpus 1, eval 3, form 18, misc-rounds 82, pagegrid 6, pro 29, render/visual 36, security 4, settings 9, shell 76, stamp 24, store 92, tools 131, util 123, vault 43, viewer 89.

| FQCN | File | Kind | Screen/Area | Round | Variant-of | Gate | Verdict | Phase | Notes |
|---|---|---|---|---|---|---|---|---|---|
| com.scanwhirl.app.B4UtilsFixTest | app/src/test/java/com/scanwhirl/app/B4UtilsFixTest.kt | REGRESSION | misc-rounds | B4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.DataExtractionRulesTest | app/src/test/java/com/scanwhirl/app/DataExtractionRulesTest.kt | BEHAVIOR | misc-rounds | G2-HONESTY | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.FixCopyTest | app/src/test/java/com/scanwhirl/app/FixCopyTest.kt | REGRESSION | vault | S1 | — | unit | MERGE→one vault-setup regression class | 3 | §4E vault rework chain — scenario-diff first (H1–H4/MUST-FIX/clipboard); Med–High security risk; keep legacy-PIN migration |
| com.scanwhirl.app.FixVault2FinalTest | app/src/test/java/com/scanwhirl/app/FixVault2FinalTest.kt | REGRESSION | vault | FixVault2 (inferred) | — | unit | MERGE→one vault-setup regression class | 3 | §4E vault rework chain — scenario-diff first (H1–H4/MUST-FIX/clipboard); Med–High security risk; keep legacy-PIN migration |
| com.scanwhirl.app.FixVault2ReworkTest | app/src/test/java/com/scanwhirl/app/FixVault2ReworkTest.kt | REGRESSION | vault | FixVault2 (inferred) | — | unit | MERGE→one vault-setup regression class | 3 | §4E vault rework chain — scenario-diff first (H1–H4/MUST-FIX/clipboard); Med–High security risk; keep legacy-PIN migration |
| com.scanwhirl.app.FixVault2Test | app/src/test/java/com/scanwhirl/app/FixVault2Test.kt | REGRESSION | vault | FixVault2 (inferred) | — | unit | MERGE→one vault-setup regression class | 3 | §4E vault rework chain — scenario-diff first (H1–H4/MUST-FIX/clipboard); Med–High security risk; keep legacy-PIN migration |
| com.scanwhirl.app.G1PrivacyFixTest | app/src/test/java/com/scanwhirl/app/G1PrivacyFixTest.kt | REGRESSION | misc-rounds | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.G4SmallFixTest | app/src/test/java/com/scanwhirl/app/G4SmallFixTest.kt | REGRESSION | misc-rounds | G4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.HindiGlossaryTermsTest | app/src/test/java/com/scanwhirl/app/HindiGlossaryTermsTest.kt | BEHAVIOR | misc-rounds | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.HindiStringsHygieneTest | app/src/test/java/com/scanwhirl/app/HindiStringsHygieneTest.kt | BEHAVIOR | misc-rounds | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ManifestPrivacyTest | app/src/test/java/com/scanwhirl/app/ManifestPrivacyTest.kt | BEHAVIOR | misc-rounds | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.OrientationPolicyTest | app/src/test/java/com/scanwhirl/app/OrientationPolicyTest.kt | BEHAVIOR | misc-rounds | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.RecoveryFileTestSupport | app/src/test/java/com/scanwhirl/app/RecoveryFileTestSupport.kt | SUPPORT | misc-rounds | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747); top-level functions only (no column-0 class) |
| com.scanwhirl.app.S2AppStartupThreadTest | app/src/test/java/com/scanwhirl/app/S2AppStartupThreadTest.kt | BEHAVIOR | misc-rounds | S2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.StringFormatContractTest | app/src/test/java/com/scanwhirl/app/StringFormatContractTest.kt | BEHAVIOR | misc-rounds | T46 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.StringsNoLongDashTest | app/src/test/java/com/scanwhirl/app/StringsNoLongDashTest.kt | BEHAVIOR | misc-rounds | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.VaultCredentialThreadTest | app/src/test/java/com/scanwhirl/app/VaultCredentialThreadTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.VaultHonestyTextTest | app/src/test/java/com/scanwhirl/app/VaultHonestyTextTest.kt | BEHAVIOR | vault | G2-HONESTY | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.VaultPickerStaleResultTest | app/src/test/java/com/scanwhirl/app/VaultPickerStaleResultTest.kt | BEHAVIOR | vault | F1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.atlas.ScreenAtlasTest | app/src/test/java/com/scanwhirl/app/atlas/ScreenAtlasTest.kt | VISUAL-GATE | atlas | atlas | — | atlas | KEEP | 1 | out-of-floor evidence — excluded in app/build.gradle.kts unless -Pscanwhirl.atlas/corpus=true; 1 @Test |
| com.scanwhirl.app.corpus.CorpusToolsTest | app/src/test/java/com/scanwhirl/app/corpus/CorpusToolsTest.kt | BEHAVIOR | corpus | corpus (inferred) | — | corpus | KEEP | 1 | out-of-floor evidence — excluded in app/build.gradle.kts unless -Pscanwhirl.atlas/corpus=true; 1 @Test |
| com.scanwhirl.app.cz.CzReviewManifestTest | app/src/test/java/com/scanwhirl/app/cz/CzReviewManifestTest.kt | BEHAVIOR | misc-rounds | CZ (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.cz.CzSettingsLifecycleTest | app/src/test/java/com/scanwhirl/app/cz/CzSettingsLifecycleTest.kt | REGRESSION | settings | CZ (inferred) | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.cz.CzTextSizePrefsTest | app/src/test/java/com/scanwhirl/app/cz/CzTextSizePrefsTest.kt | REGRESSION | settings | CZ (inferred) | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.designfix6.DesignFix6RenderTest | app/src/test/java/com/scanwhirl/app/designfix6/DesignFix6RenderTest.kt | PROBE-LEGACY | misc-rounds | DesignFix6 (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified |
| com.scanwhirl.app.eval.DetectQuadVideoEval | app/src/test/java/com/scanwhirl/app/eval/DetectQuadVideoEval.kt | PROBE-LEGACY | eval | eval | — | owner-flag | DROP-CANDIDATE→tools | 1 | §4A eval/report probe — move to tools/owner-QA scripts; flag-gated/no-op in CI so gate coverage is unchanged |
| com.scanwhirl.app.eval.L5OwnerEvalTest | app/src/test/java/com/scanwhirl/app/eval/L5OwnerEvalTest.kt | PROBE-LEGACY | eval | L5 | — | owner-flag | DROP-CANDIDATE→tools | 1 | §4A eval/report probe — move to tools/owner-QA scripts; flag-gated/no-op in CI so gate coverage is unchanged; owner-flag sentinel: L5_EVAL_ON |
| com.scanwhirl.app.eval.ScanEnhancePreviewEvalTest | app/src/test/java/com/scanwhirl/app/eval/ScanEnhancePreviewEvalTest.kt | PROBE-LEGACY | eval | eval | — | owner-flag | DROP-CANDIDATE→tools | 1 | §4A eval/report probe — move to tools/owner-QA scripts; flag-gated/no-op in CI so gate coverage is unchanged; owner-flag sentinel: owner evaluation |
| com.scanwhirl.app.fontcap.FontScaleCapTest | app/src/test/java/com/scanwhirl/app/fontcap/FontScaleCapTest.kt | BEHAVIOR | misc-rounds | fontcap | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.ExactKbEncoderTest | app/src/test/java/com/scanwhirl/app/form1/ExactKbEncoderTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.FitInsideTest | app/src/test/java/com/scanwhirl/app/form1/FitInsideTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.FormAsyncIdle | app/src/test/java/com/scanwhirl/app/form1/FormAsyncIdle.kt | SUPPORT | form | form1 (inferred) | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.form1.FormF2ActivityTest | app/src/test/java/com/scanwhirl/app/form1/FormF2ActivityTest.kt | BEHAVIOR | form | FormF2 (inferred) | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.form1.FormF2UiCritiqueTest | app/src/test/java/com/scanwhirl/app/form1/FormF2UiCritiqueTest.kt | BEHAVIOR | form | FormF2 (inferred) | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.form1.FormFEncoderTest | app/src/test/java/com/scanwhirl/app/form1/FormFEncoderTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.FormFLogicTest | app/src/test/java/com/scanwhirl/app/form1/FormFLogicTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.FormFx2PhoneEvidenceTest | app/src/test/java/com/scanwhirl/app/form1/FormFx2PhoneEvidenceTest.kt | PROBE-LEGACY | form | FormFx2 (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified |
| com.scanwhirl.app.form1.FormPresetsTest | app/src/test/java/com/scanwhirl/app/form1/FormPresetsTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.FormReadyActivityTest | app/src/test/java/com/scanwhirl/app/form1/FormReadyActivityTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.form1.FormReadyStringsTest | app/src/test/java/com/scanwhirl/app/form1/FormReadyStringsTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.J1AtomicPublishTest | app/src/test/java/com/scanwhirl/app/form1/J1AtomicPublishTest.kt | BEHAVIOR | form | J1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.J1PassportPresetTest | app/src/test/java/com/scanwhirl/app/form1/J1PassportPresetTest.kt | BEHAVIOR | form | J1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.J1RangeValidationTest | app/src/test/java/com/scanwhirl/app/form1/J1RangeValidationTest.kt | BEHAVIOR | form | J1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.J1RenderMatrixTest | app/src/test/java/com/scanwhirl/app/form1/J1RenderMatrixTest.kt | VISUAL-GATE | form | J1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.J1WholePhotoOutputTest | app/src/test/java/com/scanwhirl/app/form1/J1WholePhotoOutputTest.kt | BEHAVIOR | form | J1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.Sec2Form1CacheTest | app/src/test/java/com/scanwhirl/app/form1/Sec2Form1CacheTest.kt | BEHAVIOR | form | Sec2 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.form1.SignatureCleanupTest | app/src/test/java/com/scanwhirl/app/form1/SignatureCleanupTest.kt | BEHAVIOR | form | form1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.fx1.Fx1Run5DefectsTest | app/src/test/java/com/scanwhirl/app/fx1/Fx1Run5DefectsTest.kt | REGRESSION | misc-rounds | FX1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.hardening1.BoundedReadsTest | app/src/test/java/com/scanwhirl/app/hardening1/BoundedReadsTest.kt | REGRESSION | security | hardening1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.hardening1.CredentialWipeTest | app/src/test/java/com/scanwhirl/app/hardening1/CredentialWipeTest.kt | REGRESSION | security | hardening1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.hardening1.DiagnosticLogHygieneTest | app/src/test/java/com/scanwhirl/app/hardening1/DiagnosticLogHygieneTest.kt | REGRESSION | security | hardening1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.hardening1.UserContentOffMainTest | app/src/test/java/com/scanwhirl/app/hardening1/UserContentOffMainTest.kt | REGRESSION | security | hardening1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.icons.IconVectorContractTest | app/src/test/java/com/scanwhirl/app/icons/IconVectorContractTest.kt | BEHAVIOR | misc-rounds | icons (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.pdf.engine.PdfBoxEngineDigitalPagesTest | app/src/test/java/com/scanwhirl/app/pdf/engine/PdfBoxEngineDigitalPagesTest.kt | BEHAVIOR | misc-rounds | pdf.engine (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.perf.PerfHarnessTest | app/src/test/java/com/scanwhirl/app/perf/PerfHarnessTest.kt | PROBE-LEGACY | misc-rounds | perf | — | owner-flag | KEEP | 1 | owner-flag sentinel: L4_EVAL_ON |
| com.scanwhirl.app.sh2.Sh2CopyDietResourceTest | app/src/test/java/com/scanwhirl/app/sh2/Sh2CopyDietTest.kt | BEHAVIOR | misc-rounds | SH2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.sh2.Sh2CopyDietRoleEnTest | app/src/test/java/com/scanwhirl/app/sh2/Sh2CopyDietTest.kt | BEHAVIOR | misc-rounds | SH2 | com.scanwhirl.app.sh2.Sh2CopyDietRoleBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.sh2.Sh2CopyDietRoleHiTest | app/src/test/java/com/scanwhirl/app/sh2/Sh2CopyDietTest.kt | BEHAVIOR | misc-rounds | SH2 | com.scanwhirl.app.sh2.Sh2CopyDietRoleBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.sh2.Sh2SheetPolicyEnTest | app/src/test/java/com/scanwhirl/app/sh2/Sh2SheetPolicyTest.kt | REGRESSION | misc-rounds | SH2 | com.scanwhirl.app.sh2.Sh2SheetPolicyBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.sh2.Sh2SheetPolicyHiTest | app/src/test/java/com/scanwhirl/app/sh2/Sh2SheetPolicyTest.kt | REGRESSION | misc-rounds | SH2 | com.scanwhirl.app.sh2.Sh2SheetPolicyBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.store.BatchEngineTest | app/src/test/java/com/scanwhirl/app/store/BatchEngineTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.CategoryPersistTest | app/src/test/java/com/scanwhirl/app/store/CategoryPersistTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.CompressPageGeometryTest | app/src/test/java/com/scanwhirl/app/store/CompressPageGeometryTest.kt | REGRESSION | store | A4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.CompressSearchablePdfTest | app/src/test/java/com/scanwhirl/app/store/CompressSearchablePdfTest.kt | BEHAVIOR | store | CP1 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.store.CompressTargetMemoryTest | app/src/test/java/com/scanwhirl/app/store/CompressTargetMemoryTest.kt | BEHAVIOR | store | H3-2 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.store.CompressTargetNamingTest | app/src/test/java/com/scanwhirl/app/store/CompressTargetNamingTest.kt | BEHAVIOR | store | H3-6 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.CompressTargetStreamingTest | app/src/test/java/com/scanwhirl/app/store/CompressTargetStreamingTest.kt | BEHAVIOR | store | H3-2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.DerivedDataTest | app/src/test/java/com/scanwhirl/app/store/DerivedDataTest.kt | BEHAVIOR | store | W7b-3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.DigitalStorageTest | app/src/test/java/com/scanwhirl/app/store/DigitalStorageTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.DocFixtures | app/src/test/java/com/scanwhirl/app/store/DocFixtures.kt | SUPPORT | store | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.store.DocumentNamesRepositoryTest | app/src/test/java/com/scanwhirl/app/store/DocumentNamesRepositoryTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.DocumentNamesTest | app/src/test/java/com/scanwhirl/app/store/DocumentNamesTest.kt | BEHAVIOR | store | R22 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.DraftEngineTest | app/src/test/java/com/scanwhirl/app/store/DraftEngineTest.kt | BEHAVIOR | store | I7 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.DraftStateLoadsTest | app/src/test/java/com/scanwhirl/app/store/DraftStateLoadsTest.kt | BEHAVIOR | store | L5-2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ExcelStoredTextTest | app/src/test/java/com/scanwhirl/app/store/ExcelStoredTextTest.kt | BEHAVIOR | store | H4-2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ExportAuthorizationMatrixTest | app/src/test/java/com/scanwhirl/app/store/ExportAuthorizationMatrixTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ExportHonestT37Test | app/src/test/java/com/scanwhirl/app/store/ExportHonestT37Test.kt | BEHAVIOR | store | T37-EXPORT | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ExportRoutesFailClosedTest | app/src/test/java/com/scanwhirl/app/store/ExportRoutesFailClosedTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ExternalTargetGeometryRegressionTest | app/src/test/java/com/scanwhirl/app/store/ExternalTargetGeometryRegressionTest.kt | REGRESSION | store | B4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.Faults | app/src/test/java/com/scanwhirl/app/store/Faults.kt | SUPPORT | store | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.store.FfO3SearchablePrefIndependenceTest | app/src/test/java/com/scanwhirl/app/store/FfO3SearchablePrefIndependenceTest.kt | BEHAVIOR | store | FfO3 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.FolderWriteOrderL1Lib3Test | app/src/test/java/com/scanwhirl/app/store/FolderWriteOrderL1Lib3Test.kt | BEHAVIOR | store | L1lib3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.G1DigestFailureRedTest | app/src/test/java/com/scanwhirl/app/store/G1DigestFailureRedTest.kt | REGRESSION | store | G1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.G1FinalReReviewTest | app/src/test/java/com/scanwhirl/app/store/G1FinalReReviewTest.kt | BEHAVIOR | store | G1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.G1LeadDecisionsTest | app/src/test/java/com/scanwhirl/app/store/G1LeadDecisionsTest.kt | BEHAVIOR | store | G1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.G1RecoveryIsolationTest | app/src/test/java/com/scanwhirl/app/store/G1RecoveryIsolationTest.kt | BEHAVIOR | store | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.G1RefilterOomTest | app/src/test/java/com/scanwhirl/app/store/G1RefilterOomTest.kt | BEHAVIOR | store | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.G1ReworkTest | app/src/test/java/com/scanwhirl/app/store/G1ReworkTest.kt | BEHAVIOR | store | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.G1StagingReReviewTest | app/src/test/java/com/scanwhirl/app/store/G1StagingReReviewTest.kt | BEHAVIOR | store | G1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.HostSampleExportTest | app/src/test/java/com/scanwhirl/app/store/HostSampleExportTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ImportDiscardRebootTest | app/src/test/java/com/scanwhirl/app/store/ImportDiscardRebootTest.kt | BEHAVIOR | store | U1b | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ImportDiscardSourceTest | app/src/test/java/com/scanwhirl/app/store/ImportDiscardSourceTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ImportDiscardStoreTest | app/src/test/java/com/scanwhirl/app/store/ImportDiscardStoreTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.J34StampPublishTest | app/src/test/java/com/scanwhirl/app/store/J34StampPublishTest.kt | BEHAVIOR | store | J34 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.J5DurableUndoTest | app/src/test/java/com/scanwhirl/app/store/J5DurableUndoTest.kt | BEHAVIOR | store | J5 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.LegacyRc4Encryptor | app/src/test/java/com/scanwhirl/app/store/LegacyRc4Encryptor.kt | SUPPORT | store | LegacyRc4 (inferred) | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.store.LibraryMetaL1LibTest | app/src/test/java/com/scanwhirl/app/store/LibraryMetaL1LibTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.LockGuardTest | app/src/test/java/com/scanwhirl/app/store/LockGuardTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.MaskAadhaarFlowTest | app/src/test/java/com/scanwhirl/app/store/MaskAadhaarFlowTest.kt | BEHAVIOR | store | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.O1OfficeExportHonestyTest | app/src/test/java/com/scanwhirl/app/store/O1OfficeExportHonestyTest.kt | REGRESSION | store | O1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.O1ReviewFixTest | app/src/test/java/com/scanwhirl/app/store/O1ReviewFixTest.kt | REGRESSION | store | O1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrConsistencyTest | app/src/test/java/com/scanwhirl/app/store/OcrConsistencyTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrIndexerOomTest | app/src/test/java/com/scanwhirl/app/store/OcrIndexerOomTest.kt | BEHAVIOR | store | C06 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrIndexerRetryTest | app/src/test/java/com/scanwhirl/app/store/OcrIndexerRetryTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrIndexerTest | app/src/test/java/com/scanwhirl/app/store/OcrIndexerTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrLanguageSwitchTest | app/src/test/java/com/scanwhirl/app/store/OcrLanguageSwitchTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrPartialEditTest | app/src/test/java/com/scanwhirl/app/store/OcrPartialEditTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrQueueD04Test | app/src/test/java/com/scanwhirl/app/store/OcrQueueD04Test.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrStoreAtomicEditTest | app/src/test/java/com/scanwhirl/app/store/OcrStoreAtomicEditTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrStoreLocaleTest | app/src/test/java/com/scanwhirl/app/store/OcrStoreLocaleTest.kt | BEHAVIOR | store | H4-3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OcrStoreTest | app/src/test/java/com/scanwhirl/app/store/OcrStoreTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.OpPublishTest | app/src/test/java/com/scanwhirl/app/store/OpPublishTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.PageOrderIntegrationTest | app/src/test/java/com/scanwhirl/app/store/PageOrderIntegrationTest.kt | BEHAVIOR | store | X1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.PageSelectTest | app/src/test/java/com/scanwhirl/app/store/PageSelectTest.kt | BEHAVIOR | store | T5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.PasswordSwapRecoveryTest | app/src/test/java/com/scanwhirl/app/store/PasswordSwapRecoveryTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.PdfAExportTest | app/src/test/java/com/scanwhirl/app/store/PdfAExportTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.PdfInvariants | app/src/test/java/com/scanwhirl/app/store/PdfInvariants.kt | SUPPORT | store | I1 | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.store.PdfInvariantsTest | app/src/test/java/com/scanwhirl/app/store/PdfInvariantsTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.PdfPasswordOffMainTest | app/src/test/java/com/scanwhirl/app/store/PdfPasswordOffMainTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.PendingReviewStateTest | app/src/test/java/com/scanwhirl/app/store/PendingReviewStateTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ProtectedPdfExportTest | app/src/test/java/com/scanwhirl/app/store/ProtectedPdfExportTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ProtectionStateTest | app/src/test/java/com/scanwhirl/app/store/ProtectionStateTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.RcpickerImportCancelTest | app/src/test/java/com/scanwhirl/app/store/RcpickerImportCancelTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.RedactionDestructiveTest | app/src/test/java/com/scanwhirl/app/store/RedactionDestructiveTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.RenameCrashSafeL1Lib2Test | app/src/test/java/com/scanwhirl/app/store/RenameCrashSafeL1Lib2Test.kt | BEHAVIOR | store | L1lib2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.RsExternalCompressRejectTest | app/src/test/java/com/scanwhirl/app/store/RsExternalCompressRejectTest.kt | BEHAVIOR | store | R2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.S1OomSaveTest | app/src/test/java/com/scanwhirl/app/store/S1OomSaveTest.kt | BEHAVIOR | store | S1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.S2PruneStaleStagingTest | app/src/test/java/com/scanwhirl/app/store/S2PruneStaleStagingTest.kt | BEHAVIOR | store | S2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.S2ReplaceStagingPreserveTest | app/src/test/java/com/scanwhirl/app/store/S2ReplaceStagingPreserveTest.kt | BEHAVIOR | store | S2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SafePublishTest | app/src/test/java/com/scanwhirl/app/store/SafePublishTest.kt | BEHAVIOR | store | J2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SaveReservationConcurrencyTest | app/src/test/java/com/scanwhirl/app/store/SaveReservationConcurrencyTest.kt | BEHAVIOR | store | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SaveReservationRecoveryTest | app/src/test/java/com/scanwhirl/app/store/SaveReservationRecoveryTest.kt | BEHAVIOR | store | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SaveReviewIdentityTest | app/src/test/java/com/scanwhirl/app/store/SaveReviewIdentityTest.kt | BEHAVIOR | store | R1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SaveTransactionTest | app/src/test/java/com/scanwhirl/app/store/SaveTransactionTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ScanRepoPageOrderTest | app/src/test/java/com/scanwhirl/app/store/ScanRepoPageOrderTest.kt | BEHAVIOR | store | I1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ScanRepositoryTest | app/src/test/java/com/scanwhirl/app/store/ScanRepositoryTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SearchIndexBackfillTest | app/src/test/java/com/scanwhirl/app/store/SearchIndexBackfillTest.kt | BEHAVIOR | store | T41-SEARCH | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SearchablePdfHindiTest | app/src/test/java/com/scanwhirl/app/store/SearchablePdfHindiTest.kt | BEHAVIOR | store | H4-1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.Sec2RecognitionPublisherTest | app/src/test/java/com/scanwhirl/app/store/Sec2RecognitionPublisherTest.kt | BEHAVIOR | store | Sec2 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SelectionExtractProtectionTest | app/src/test/java/com/scanwhirl/app/store/SelectionExtractProtectionTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SignatureStoreBitmapTest | app/src/test/java/com/scanwhirl/app/store/SignatureStoreBitmapTest.kt | BEHAVIOR | store | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SignatureStoreTest | app/src/test/java/com/scanwhirl/app/store/SignatureStoreTest.kt | BEHAVIOR | store | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.SplitNamingFixUiTest | app/src/test/java/com/scanwhirl/app/store/SplitNamingFixUiTest.kt | REGRESSION | store | F9 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.StaleRevisionExportTest | app/src/test/java/com/scanwhirl/app/store/StaleRevisionExportTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ToolOutputKeepsTextTest | app/src/test/java/com/scanwhirl/app/store/ToolOutputKeepsTextTest.kt | BEHAVIOR | store | H3-5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ToolPublishTest | app/src/test/java/com/scanwhirl/app/store/ToolPublishTest.kt | BEHAVIOR | store | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.ToolsEngineTest | app/src/test/java/com/scanwhirl/app/store/ToolsEngineTest.kt | BEHAVIOR | store | L4 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.store.TrashTest | app/src/test/java/com/scanwhirl/app/store/TrashTest.kt | BEHAVIOR | store | M07 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.UnlockRecoveryTest | app/src/test/java/com/scanwhirl/app/store/UnlockRecoveryTest.kt | BEHAVIOR | store | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.WordNeedsTextFixResultTest | app/src/test/java/com/scanwhirl/app/store/WordNeedsTextFixResultTest.kt | REGRESSION | store | N2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.WordReadingOrderTest | app/src/test/java/com/scanwhirl/app/store/WordReadingOrderTest.kt | BEHAVIOR | store | T38 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.FullBackupBudgetTest | app/src/test/java/com/scanwhirl/app/store/backup/FullBackupBudgetTest.kt | BEHAVIOR | backup | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.FullBackupFramingTest | app/src/test/java/com/scanwhirl/app/store/backup/FullBackupFramingTest.kt | BEHAVIOR | backup | F4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.FullBackupIntegrityTest | app/src/test/java/com/scanwhirl/app/store/backup/FullBackupIntegrityTest.kt | BEHAVIOR | backup | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.FullBackupPendingVaultTest | app/src/test/java/com/scanwhirl/app/store/backup/FullBackupPendingVaultTest.kt | BEHAVIOR | backup | F1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.FullBackupTest | app/src/test/java/com/scanwhirl/app/store/backup/FullBackupTest.kt | BEHAVIOR | backup | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.RecentToolsBackupScopeTest | app/src/test/java/com/scanwhirl/app/store/backup/RecentToolsBackupScopeTest.kt | BEHAVIOR | backup | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.RestoreWarningLocalizationTest | app/src/test/java/com/scanwhirl/app/store/backup/RestoreWarningLocalizationTest.kt | BEHAVIOR | backup | G2-HONESTY | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.Sec1TextLimitRegressionTest | app/src/test/java/com/scanwhirl/app/store/backup/Sec1TextLimitRegressionTest.kt | REGRESSION | backup | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.Sec1TextLimitTest | app/src/test/java/com/scanwhirl/app/store/backup/Sec1TextLimitTest.kt | BEHAVIOR | backup | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.backup.VaultBackupBudgetTest | app/src/test/java/com/scanwhirl/app/store/backup/VaultBackupBudgetTest.kt | BEHAVIOR | backup | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.resultauthority.ResultRemovalAuthorityTest | app/src/test/java/com/scanwhirl/app/store/resultauthority/ResultRemovalAuthorityTest.kt | BEHAVIOR | store | Task04 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.FakeVaultKeys | app/src/test/java/com/scanwhirl/app/store/vault/FakeVaultKeys.kt | SUPPORT | vault | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.store.vault.Round2VaultRestoreTest | app/src/test/java/com/scanwhirl/app/store/vault/Round2VaultRestoreTest.kt | BEHAVIOR | vault | Round2 (inferred) | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.store.vault.Sec1KeyWipeTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec1KeyWipeTest.kt | BEHAVIOR | vault | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec1VaultGateRegressionTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec1VaultGateRegressionTest.kt | REGRESSION | vault | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec1VaultGateTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec1VaultGateTest.kt | BEHAVIOR | vault | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec1VaultPurgeRegressionTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec1VaultPurgeRegressionTest.kt | REGRESSION | vault | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec1VaultPurgeTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec1VaultPurgeTest.kt | BEHAVIOR | vault | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec1VaultStartupPurgeTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec1VaultStartupPurgeTest.kt | BEHAVIOR | vault | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec2KeyWipeTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec2KeyWipeTest.kt | BEHAVIOR | vault | Sec2 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec2VaultOcrLockRegressionTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec2VaultOcrLockRegressionTest.kt | REGRESSION | vault | Sec2 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec2VaultOcrLockTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec2VaultOcrLockTest.kt | BEHAVIOR | vault | Sec2 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.Sec2VaultRemovalPurgeTest | app/src/test/java/com/scanwhirl/app/store/vault/Sec2VaultRemovalPurgeTest.kt | BEHAVIOR | vault | Sec2 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.StreamIntegrityFixture | app/src/test/java/com/scanwhirl/app/store/vault/StreamIntegrityFixture.kt | SUPPORT | vault | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.store.vault.StreamIntegrityTest | app/src/test/java/com/scanwhirl/app/store/vault/StreamIntegrityTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultBackupFramingTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultBackupFramingTest.kt | BEHAVIOR | backup | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultControlBlobTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultControlBlobTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.store.vault.VaultCryptoTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultCryptoTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultLegacyStreamTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultLegacyStreamTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultPasscodeGateTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultPasscodeGateTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultPasswordsPendingTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultPasswordsPendingTest.kt | BEHAVIOR | vault | F1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultPasswordsTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultPasswordsTest.kt | BEHAVIOR | vault | L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultSessionPolicyTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultSessionPolicyTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultSessionTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultSessionTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.store.vault.VaultStoreTest | app/src/test/java/com/scanwhirl/app/store/vault/VaultStoreTest.kt | BEHAVIOR | vault | L2 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.tools.B3UnknownSourceSizeTest | app/src/test/java/com/scanwhirl/app/tools/B3UnknownSourceSizeTest.kt | BEHAVIOR | tools | B3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.CameraPageCapConsistencyTest | app/src/test/java/com/scanwhirl/app/tools/CameraPageCapConsistencyTest.kt | BEHAVIOR | tools | T19 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.CameraPageCapTest | app/src/test/java/com/scanwhirl/app/tools/CameraPageCapTest.kt | BEHAVIOR | tools | T15 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.tools.ChatgptResizeRegressionsTest | app/src/test/java/com/scanwhirl/app/tools/ChatgptResizeRegressionsTest.kt | REGRESSION | tools | RZ2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.FFRExactResizeTest | app/src/test/java/com/scanwhirl/app/tools/FFRExactResizeTest.kt | BEHAVIOR | tools | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.FFRResizeLifecycleTest | app/src/test/java/com/scanwhirl/app/tools/FFRResizeLifecycleTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.GalleryCropLeakTest | app/src/test/java/com/scanwhirl/app/tools/GalleryCropLeakTest.kt | BEHAVIOR | tools | C04 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.GalleryCropTest | app/src/test/java/com/scanwhirl/app/tools/GalleryCropTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.O1OfficeHindiTextTest | app/src/test/java/com/scanwhirl/app/tools/O1OfficeHindiTextTest.kt | BEHAVIOR | tools | O1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.PdfACommitSafetyTest | app/src/test/java/com/scanwhirl/app/tools/PdfACommitSafetyTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.Pm1ResizeOutputFailureTest | app/src/test/java/com/scanwhirl/app/tools/Pm1ResizeOutputFailureTest.kt | BEHAVIOR | tools | Pm1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.Pm4ResizeEnglishTextBudgetTest | app/src/test/java/com/scanwhirl/app/tools/Pm4ResizeTextBudgetTest.kt | BEHAVIOR | tools | Pm4 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.Pm4ResizeHindiTextBudgetTest | app/src/test/java/com/scanwhirl/app/tools/Pm4ResizeTextBudgetTest.kt | BEHAVIOR | tools | Pm4 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.ResizeCommitSafetyTest | app/src/test/java/com/scanwhirl/app/tools/ResizeCommitSafetyTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.ResizeCropDefectTest | app/src/test/java/com/scanwhirl/app/tools/ResizeCropDefectTest.kt | REGRESSION | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.RzGrowthContractTest | app/src/test/java/com/scanwhirl/app/tools/RzGrowthContractTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.S1GalleryCropReceiverTest | app/src/test/java/com/scanwhirl/app/tools/S1GalleryCropReceiverTest.kt | BEHAVIOR | tools | S1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.S1GalleryCropRotationTest | app/src/test/java/com/scanwhirl/app/tools/S1GalleryCropRotationTest.kt | BEHAVIOR | tools | S1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.tools.ToolFailureWordingTest | app/src/test/java/com/scanwhirl/app/tools/ToolFailureWordingTest.kt | BEHAVIOR | tools | H2-5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.B2RotationPendingResultTest | app/src/test/java/com/scanwhirl/app/ui/B2RotationPendingResultTest.kt | BEHAVIOR | viewer | B2 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.BrandIdentityTest | app/src/test/java/com/scanwhirl/app/ui/BrandIdentityTest.kt | BEHAVIOR | viewer | W8 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.CategoryPickerSheetTest | app/src/test/java/com/scanwhirl/app/ui/CategoryPickerSheetTest.kt | BEHAVIOR | viewer | T4 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ChangePasswordSheetTest | app/src/test/java/com/scanwhirl/app/ui/ChangePasswordSheetTest.kt | BEHAVIOR | viewer | W8 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.CompareLifecycleTest | app/src/test/java/com/scanwhirl/app/ui/CompareLifecycleTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.CropPanelTest | app/src/test/java/com/scanwhirl/app/ui/CropPanelTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.DirectScanSaveTest | app/src/test/java/com/scanwhirl/app/ui/DirectScanSaveTest.kt | BEHAVIOR | viewer | M08 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.DocumentActionsSheetTest | app/src/test/java/com/scanwhirl/app/ui/DocumentActionsSheetTest.kt | BEHAVIOR | viewer | B2 | — | unit | KEEP | 3 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.DocumentViewerDraftFlowTest | app/src/test/java/com/scanwhirl/app/ui/DocumentViewerDraftFlowTest.kt | REGRESSION | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.DocumentViewerProtectFreeTest | app/src/test/java/com/scanwhirl/app/ui/DocumentViewerProtectFreeTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.DocumentViewerReaderUiTest | app/src/test/java/com/scanwhirl/app/ui/DocumentViewerReaderUiTest.kt | BEHAVIOR | viewer | V3 | — | unit | KEEP | 3 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.DocumentWorkspaceEn320Test | app/src/test/java/com/scanwhirl/app/ui/DocumentWorkspaceUiTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentWorkspaceBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses; mixed class — secondary geometry tags (§2.2 caution); DocumentWorkspaceBase mixes interaction+geometry (§2.2) |
| com.scanwhirl.app.ui.DocumentWorkspaceEn360Test | app/src/test/java/com/scanwhirl/app/ui/DocumentWorkspaceUiTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentWorkspaceBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses; mixed class — secondary geometry tags (§2.2 caution); DocumentWorkspaceBase mixes interaction+geometry (§2.2) |
| com.scanwhirl.app.ui.DocumentWorkspaceHi320Test | app/src/test/java/com/scanwhirl/app/ui/DocumentWorkspaceUiTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentWorkspaceBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses; mixed class — secondary geometry tags (§2.2 caution); DocumentWorkspaceBase mixes interaction+geometry (§2.2) |
| com.scanwhirl.app.ui.DocumentWorkspaceHi360Test | app/src/test/java/com/scanwhirl/app/ui/DocumentWorkspaceUiTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentWorkspaceBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses; mixed class — secondary geometry tags (§2.2 caution); DocumentWorkspaceBase mixes interaction+geometry (§2.2) |
| com.scanwhirl.app.ui.ExportActionsFixResultTest | app/src/test/java/com/scanwhirl/app/ui/ExportActionsFixResultTest.kt | REGRESSION | viewer | H1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ExportNamesWiringTest | app/src/test/java/com/scanwhirl/app/ui/ExportNamesWiringTest.kt | REGRESSION | viewer | H2-1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ExportResultCompareEnTest | app/src/test/java/com/scanwhirl/app/ui/ExportResultCompareTest.kt | BEHAVIOR | viewer | — | com.scanwhirl.app.ui.ExportResultCompareBase | unit | KEEP | 3 | variant: En |
| com.scanwhirl.app.ui.ExportResultCompareHiTest | app/src/test/java/com/scanwhirl/app/ui/ExportResultCompareTest.kt | BEHAVIOR | viewer | — | com.scanwhirl.app.ui.ExportResultCompareBase | unit | KEEP | 3 | variant: Hi |
| com.scanwhirl.app.ui.F4SmallFixesTest | app/src/test/java/com/scanwhirl/app/ui/F4SmallFixesTest.kt | REGRESSION | viewer | F4 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ImageImportPipelineTest | app/src/test/java/com/scanwhirl/app/ui/ImageImportPipelineTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ImportDiscardNoticeTest | app/src/test/java/com/scanwhirl/app/ui/ImportDiscardNoticeTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ImportPdfFixFlowTest | app/src/test/java/com/scanwhirl/app/ui/ImportPdfFixFlowTest.kt | REGRESSION | viewer | F5 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ImportSheetNarrowTest | app/src/test/java/com/scanwhirl/app/ui/ImportSheetTest.kt | BEHAVIOR | viewer | W8 | com.scanwhirl.app.ui.ImportSheetBase | unit | KEEP | 3 | variant: Narrow |
| com.scanwhirl.app.ui.ImportSheetTest | app/src/test/java/com/scanwhirl/app/ui/ImportSheetTest.kt | BEHAVIOR | viewer | W8 | com.scanwhirl.app.ui.ImportSheetBase | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.InsertPhotosCropFixInsertCropTest | app/src/test/java/com/scanwhirl/app/ui/InsertPhotosCropFixInsertCropTest.kt | REGRESSION | viewer | A8 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.J5PdfReaderOrganizeTest | app/src/test/java/com/scanwhirl/app/ui/J5PdfReaderOrganizeTest.kt | BEHAVIOR | viewer | J5 (inferred) | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.J5SummaryCopyTest | app/src/test/java/com/scanwhirl/app/ui/J5SummaryCopyTest.kt | BEHAVIOR | viewer | J5 (inferred) | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.LanguageSummaryTest | app/src/test/java/com/scanwhirl/app/ui/LanguageSummaryTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.LiveMoreSheetFreeTest | app/src/test/java/com/scanwhirl/app/ui/LiveMoreSheetFreeTest.kt | BEHAVIOR | viewer | W8 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.LiveThemeRepaintTest | app/src/test/java/com/scanwhirl/app/ui/LiveThemeRepaintTest.kt | BEHAVIOR | viewer | U1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.LiveVaultEntryTest | app/src/test/java/com/scanwhirl/app/ui/LiveVaultEntryTest.kt | BEHAVIOR | vault | W8 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.MultiShareSitesFixShareTest | app/src/test/java/com/scanwhirl/app/ui/MultiShareSitesFixShareTest.kt | REGRESSION | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrAtomicSaveTest | app/src/test/java/com/scanwhirl/app/ui/OcrAtomicSaveTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrChipSpacingFixUiTest | app/src/test/java/com/scanwhirl/app/ui/OcrChipSpacingFixUiTest.kt | REGRESSION | viewer | F8 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrEditorLockedGuardTest | app/src/test/java/com/scanwhirl/app/ui/OcrEditorLockedGuardTest.kt | REGRESSION | viewer | C2 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrEditorPageOrderTest | app/src/test/java/com/scanwhirl/app/ui/OcrEditorPageOrderTest.kt | BEHAVIOR | viewer | X1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrEditorSaveFailureTest | app/src/test/java/com/scanwhirl/app/ui/OcrEditorSaveFailureTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrEmptyStateTest | app/src/test/java/com/scanwhirl/app/ui/OcrEmptyStateTest.kt | BEHAVIOR | viewer | S1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrExportGateTest | app/src/test/java/com/scanwhirl/app/ui/OcrExportGateTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrFootnoteD04Test | app/src/test/java/com/scanwhirl/app/ui/OcrFootnoteD04Test.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrGalleryImageFlowTest | app/src/test/java/com/scanwhirl/app/ui/OcrGalleryImageFlowTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrLabelFitTest | app/src/test/java/com/scanwhirl/app/ui/OcrLabelFitTest.kt | VISUAL-GATE | viewer | W5 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrLiveReloadTest | app/src/test/java/com/scanwhirl/app/ui/OcrLiveReloadTest.kt | BEHAVIOR | viewer | D9-1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrReadFirstTest | app/src/test/java/com/scanwhirl/app/ui/OcrReadFirstTest.kt | BEHAVIOR | viewer | W5 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrRereadLockTest | app/src/test/java/com/scanwhirl/app/ui/OcrRereadLockTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrStatusTest | app/src/test/java/com/scanwhirl/app/ui/OcrStatusTest.kt | BEHAVIOR | viewer | M06 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrTextFileSaveFixTextTest | app/src/test/java/com/scanwhirl/app/ui/OcrTextFileSaveFixTextTest.kt | REGRESSION | viewer | H5 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrTextScreenTest | app/src/test/java/com/scanwhirl/app/ui/OcrTextScreenTest.kt | BEHAVIOR | viewer | L4 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OcrTextTopFixTextTest | app/src/test/java/com/scanwhirl/app/ui/OcrTextTopFixTextTest.kt | REGRESSION | viewer | N1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.OrganizeDraftUiTest | app/src/test/java/com/scanwhirl/app/ui/OrganizeDraftUiTest.kt | BEHAVIOR | viewer | I7 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PageDeleteRotationTest | app/src/test/java/com/scanwhirl/app/ui/PageDeleteRotationTest.kt | BEHAVIOR | viewer | U2 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PageEditorDraftTest | app/src/test/java/com/scanwhirl/app/ui/PageEditorDraftTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PageViewerFilterTest | app/src/test/java/com/scanwhirl/app/ui/PageViewerFilterTest.kt | BEHAVIOR | viewer | E1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PageViewerQueuedIdentityRegressionTest | app/src/test/java/com/scanwhirl/app/ui/PageViewerQueuedIdentityRegressionTest.kt | REGRESSION | viewer | B6 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PageViewerRaceTest | app/src/test/java/com/scanwhirl/app/ui/PageViewerRaceTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PageViewerStagingDeleteTest | app/src/test/java/com/scanwhirl/app/ui/PageViewerStagingDeleteTest.kt | BEHAVIOR | viewer | E1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PdfPreviewOffMainTest | app/src/test/java/com/scanwhirl/app/ui/PdfPreviewOffMainTest.kt | BEHAVIOR | viewer | C01 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PdfViewerFindTest | app/src/test/java/com/scanwhirl/app/ui/PdfViewerFindTest.kt | BEHAVIOR | viewer | W8 | — | unit | KEEP | 3 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.PdfViewerPathSafetyTest | app/src/test/java/com/scanwhirl/app/ui/PdfViewerPathSafetyTest.kt | REGRESSION | viewer | C2 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.PdfViewerProGateTest | app/src/test/java/com/scanwhirl/app/ui/PdfViewerProGateTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.Phase5ScreensTest | app/src/test/java/com/scanwhirl/app/ui/Phase5ScreensTest.kt | BEHAVIOR | viewer | Phase5 (inferred) | — | unit | MERGE→owner screen classes | 2 | §4G dumping-ground sweep — redistribute each assert to its owner screen class (Phases 2–3); delete shell only when empty; mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.ProtectResultSummaryTest | app/src/test/java/com/scanwhirl/app/ui/ProtectResultSummaryTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.R3FitTest | app/src/test/java/com/scanwhirl/app/ui/R3FitTest.kt | VISUAL-GATE | viewer | R3 (inferred) | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ReaderDockTest | app/src/test/java/com/scanwhirl/app/ui/ReaderDockTest.kt | BEHAVIOR | viewer | F22 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.S1InsertPhotosFallbackTest | app/src/test/java/com/scanwhirl/app/ui/S1InsertPhotosFallbackTest.kt | BEHAVIOR | viewer | S1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.S2GoToPageSheetTest | app/src/test/java/com/scanwhirl/app/ui/S2GoToPageSheetTest.kt | BEHAVIOR | viewer | S2 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.S2PdfViewerLoadThreadTest | app/src/test/java/com/scanwhirl/app/ui/S2PdfViewerLoadThreadTest.kt | BEHAVIOR | viewer | S2 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ScanDirectFixFlowTest | app/src/test/java/com/scanwhirl/app/ui/ScanDirectFixFlowTest.kt | REGRESSION | viewer | F22 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ScanReviewBackTest | app/src/test/java/com/scanwhirl/app/ui/ScanReviewBackTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ScanReviewCategoryTest | app/src/test/java/com/scanwhirl/app/ui/ScanReviewCategoryTest.kt | BEHAVIOR | viewer | T4 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ScanReviewFocusArrangeTest | app/src/test/java/com/scanwhirl/app/ui/ScanReviewFocusArrangeTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.ScanReviewRecoveryTest | app/src/test/java/com/scanwhirl/app/ui/ScanReviewRecoveryTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.Sec1SecureChildScreensTest | app/src/test/java/com/scanwhirl/app/ui/Sec1SecureChildScreensTest.kt | BEHAVIOR | viewer | Sec1 (inferred) | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.SelectedCountPluralTest | app/src/test/java/com/scanwhirl/app/ui/SelectedCountPluralTest.kt | REGRESSION | viewer | C2 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.SelectionActionBarFitTest | app/src/test/java/com/scanwhirl/app/ui/SelectionActionBarFitTest.kt | VISUAL-GATE | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.SettingsAccentFixTextTest | app/src/test/java/com/scanwhirl/app/ui/SettingsAccentFixTextTest.kt | REGRESSION | settings | F2 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.SheetFooterEn320Test | app/src/test/java/com/scanwhirl/app/ui/DocumentActionsSheetFooterTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentActionsSheetFooterBase | unit | KEEP | 3 | variant: En320 |
| com.scanwhirl.app.ui.SheetFooterEn360Test | app/src/test/java/com/scanwhirl/app/ui/DocumentActionsSheetFooterTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentActionsSheetFooterBase | unit | KEEP | 3 | variant: En360 |
| com.scanwhirl.app.ui.SheetFooterHi320Test | app/src/test/java/com/scanwhirl/app/ui/DocumentActionsSheetFooterTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentActionsSheetFooterBase | unit | KEEP | 3 | variant: Hi320 |
| com.scanwhirl.app.ui.SheetFooterHi360Test | app/src/test/java/com/scanwhirl/app/ui/DocumentActionsSheetFooterTest.kt | BEHAVIOR | viewer | V3 | com.scanwhirl.app.ui.DocumentActionsSheetFooterBase | unit | KEEP | 3 | variant: Hi360 |
| com.scanwhirl.app.ui.SwThemeGalleryTest | app/src/test/java/com/scanwhirl/app/ui/SwThemeGalleryTest.kt | VISUAL-GATE | viewer | Muse-P1-GALLERY | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.SystemBarsClearanceTest | app/src/test/java/com/scanwhirl/app/ui/SystemBarsClearanceTest.kt | REGRESSION | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.TextExportTest | app/src/test/java/com/scanwhirl/app/ui/TextExportTest.kt | BEHAVIOR | viewer | M06 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.TextFitRules | app/src/test/java/com/scanwhirl/app/ui/TextFitRules.kt | SUPPORT | viewer | F1-FIT | — | unit | KEEP | 3 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ui.TextFitTest | app/src/test/java/com/scanwhirl/app/ui/TextFitTest.kt | VISUAL-GATE | viewer | T1 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ThemeGalleryRenderTest | app/src/test/java/com/scanwhirl/app/ui/ThemeGalleryRenderTest.kt | VISUAL-GATE | viewer | Muse-P1-GALLERY-RENDER | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ThemeScreenMatrixRenderTest | app/src/test/java/com/scanwhirl/app/ui/ThemeScreenMatrixRenderTest.kt | VISUAL-GATE | viewer | Muse-P1-THEME-MATRIX | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.V2VaultShareTest | app/src/test/java/com/scanwhirl/app/ui/V2VaultShareTest.kt | REGRESSION | vault | V2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.V3DockAndActionsTest | app/src/test/java/com/scanwhirl/app/ui/V3DockAndActionsTest.kt | BEHAVIOR | viewer | V3 | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.VaultReaderSessionTest | app/src/test/java/com/scanwhirl/app/ui/VaultReaderSessionTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.ViewerDockFitTest | app/src/test/java/com/scanwhirl/app/ui/ViewerDockFitTest.kt | VISUAL-GATE | viewer | F1-FIT | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.ViewerProtectSheetTest | app/src/test/java/com/scanwhirl/app/ui/ViewerProtectSheetTest.kt | BEHAVIOR | viewer | — | — | unit | KEEP | 3 |  |
| com.scanwhirl.app.ui.W5dSettingsCopyTest | app/src/test/java/com/scanwhirl/app/ui/W5dSettingsCopyTest.kt | BEHAVIOR | settings | W5d | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.W5dSettingsRenderTest | app/src/test/java/com/scanwhirl/app/ui/W5dSettingsRenderTest.kt | VISUAL-GATE | settings | W5d (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified |
| com.scanwhirl.app.ui.W8IntegrationAssertionsTest | app/src/test/java/com/scanwhirl/app/ui/W8IntegrationAssertionsTest.kt | BEHAVIOR | viewer | W8 | — | unit | MERGE→owner classes | 1 | §4D orphan/dupe — merge, keep every named scenario |
| com.scanwhirl.app.ui.a11y.AccessibilityAuditTest | app/src/test/java/com/scanwhirl/app/ui/a11y/AccessibilityAuditTest.kt | BEHAVIOR | shell | L2 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.a11y.DeadButtonAuditTest | app/src/test/java/com/scanwhirl/app/ui/a11y/DeadButtonAuditTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.a11y.SweepFixScreensTest | app/src/test/java/com/scanwhirl/app/ui/a11y/SweepFixScreensTest.kt | REGRESSION | shell | T22-FIX | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.backup.B1BackupFixTest | app/src/test/java/com/scanwhirl/app/ui/backup/B1BackupFixTest.kt | REGRESSION | backup | B1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.backup.B1BackupHonestyTest | app/src/test/java/com/scanwhirl/app/ui/backup/B1BackupHonestyTest.kt | BEHAVIOR | backup | B1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.backup.BackupHonestyTest | app/src/test/java/com/scanwhirl/app/ui/backup/BackupHonestyTest.kt | BEHAVIOR | backup | W8 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.backup.BackupWarningSheetTest | app/src/test/java/com/scanwhirl/app/ui/backup/BackupWarningSheetTest.kt | BEHAVIOR | backup | T34 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.backup.W5dBackupRenderTest | app/src/test/java/com/scanwhirl/app/ui/backup/W5dBackupRenderTest.kt | VISUAL-GATE | backup | W5d (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified; FLAG_SECURE screen — atlas cannot capture it; keep rendered evidence (§4B/§7.4) |
| com.scanwhirl.app.ui.home.HomeDocInfoReaderIntegrityTest | app/src/test/java/com/scanwhirl/app/ui/home/HomeDocInfoReaderIntegrityTest.kt | BEHAVIOR | shell | W8 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.kit.CompareViewEnTest | app/src/test/java/com/scanwhirl/app/ui/kit/CompareViewTest.kt | BEHAVIOR | render/visual | — | com.scanwhirl.app.ui.kit.CompareViewBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.kit.CompareViewHiTest | app/src/test/java/com/scanwhirl/app/ui/kit/CompareViewTest.kt | BEHAVIOR | render/visual | — | com.scanwhirl.app.ui.kit.CompareViewBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.kit.DocumentPickerVaultTest | app/src/test/java/com/scanwhirl/app/ui/kit/DocumentPickerVaultTest.kt | BEHAVIOR | vault | W6 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.F3HuntFixesTest | app/src/test/java/com/scanwhirl/app/ui/kit/F3HuntFixesTest.kt | REGRESSION | render/visual | F3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.KitComponentContractTest | app/src/test/java/com/scanwhirl/app/ui/kit/KitComponentContractTest.kt | BEHAVIOR | render/visual | C1-C8 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.kit.KitComponentsTest | app/src/test/java/com/scanwhirl/app/ui/kit/KitComponentsTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.kit.KitRenderMatrix | app/src/test/java/com/scanwhirl/app/ui/kit/KitRenderMatrix.kt | SUPPORT | render/visual | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ui.kit.KitRenderTest | app/src/test/java/com/scanwhirl/app/ui/kit/KitRenderTest.kt | VISUAL-GATE | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.KitUiInvariants | app/src/test/java/com/scanwhirl/app/ui/kit/KitUiInvariants.kt | SUPPORT | render/visual | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ui.kit.KitUiInvariantsControlTest | app/src/test/java/com/scanwhirl/app/ui/kit/KitUiInvariantsControlTest.kt | VISUAL-GATE | render/visual | — | — | unit | KEEP | 1 | negative control — keep; proves the harness can fail (§2.3) |
| com.scanwhirl.app.ui.kit.Kt1KitFixesTest | app/src/test/java/com/scanwhirl/app/ui/kit/Kt1KitFixesTest.kt | REGRESSION | render/visual | Kt1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.RcpickerPickerCancelTest | app/src/test/java/com/scanwhirl/app/ui/kit/RcpickerPickerCancelTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.SheetFooterU3Test | app/src/test/java/com/scanwhirl/app/ui/kit/SheetFooterU3Test.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.kit.SwMotionTest | app/src/test/java/com/scanwhirl/app/ui/kit/SwMotionTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.SwThemeApplierTest | app/src/test/java/com/scanwhirl/app/ui/kit/SwThemeApplierTest.kt | VISUAL-GATE | render/visual | Muse-P1-APPLIER | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.SwThemeContrastTest | app/src/test/java/com/scanwhirl/app/ui/kit/SwThemeContrastTest.kt | VISUAL-GATE | render/visual | Muse-P1-T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.SwThemeResolverTest | app/src/test/java/com/scanwhirl/app/ui/kit/SwThemeResolverTest.kt | VISUAL-GATE | render/visual | Muse-P1-RESOLVER | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.SwThemeSpikeTest | app/src/test/java/com/scanwhirl/app/ui/kit/SwThemeSpikeTest.kt | PROBE | render/visual | Muse-P1-SPIKE | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.SwThemeTest | app/src/test/java/com/scanwhirl/app/ui/kit/SwThemeTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.TilesFixUiTest | app/src/test/java/com/scanwhirl/app/ui/kit/TilesFixUiTest.kt | REGRESSION | render/visual | F6 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.ToolNamesCouncilParityTest | app/src/test/java/com/scanwhirl/app/ui/kit/ToolNamesCouncilTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.ToolNamesCouncilRegistryTest | app/src/test/java/com/scanwhirl/app/ui/kit/ToolNamesCouncilTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.ToolRegistryTest | app/src/test/java/com/scanwhirl/app/ui/kit/ToolRegistryTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.ToolRowProFitTest | app/src/test/java/com/scanwhirl/app/ui/kit/ToolRowProFitTest.kt | VISUAL-GATE | pro | F2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.ToolTileNameFitEn360Test | app/src/test/java/com/scanwhirl/app/ui/kit/ToolNamesCouncilTest.kt | VISUAL-GATE | render/visual | — | com.scanwhirl.app.ui.kit.ToolTileNameFitBase | unit | KEEP | 1 | variant: En360 |
| com.scanwhirl.app.ui.kit.ToolTileNameFitEn411Test | app/src/test/java/com/scanwhirl/app/ui/kit/ToolNamesCouncilTest.kt | VISUAL-GATE | render/visual | — | com.scanwhirl.app.ui.kit.ToolTileNameFitBase | unit | KEEP | 1 | variant: En411 |
| com.scanwhirl.app.ui.kit.ToolTileNameFitHi360Test | app/src/test/java/com/scanwhirl/app/ui/kit/ToolNamesCouncilTest.kt | VISUAL-GATE | render/visual | — | com.scanwhirl.app.ui.kit.ToolTileNameFitBase | unit | KEEP | 1 | variant: Hi360 |
| com.scanwhirl.app.ui.kit.ToolTileNameFitHi411Test | app/src/test/java/com/scanwhirl/app/ui/kit/ToolNamesCouncilTest.kt | VISUAL-GATE | render/visual | — | com.scanwhirl.app.ui.kit.ToolTileNameFitBase | unit | KEEP | 1 | variant: Hi411 |
| com.scanwhirl.app.ui.kit.ToolTileProBadgeEnTest | app/src/test/java/com/scanwhirl/app/ui/kit/ToolTileProBadgeScaleTest.kt | BEHAVIOR | pro | B2-M1 | com.scanwhirl.app.ui.kit.ToolTileProBadgeBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.kit.ToolTileProBadgeHiTest | app/src/test/java/com/scanwhirl/app/ui/kit/ToolTileProBadgeScaleTest.kt | BEHAVIOR | pro | B2-M1 | com.scanwhirl.app.ui.kit.ToolTileProBadgeBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.kit.ToolTileQuickEdgeTest | app/src/test/java/com/scanwhirl/app/ui/kit/ToolTileQuickEdgeTest.kt | BEHAVIOR | render/visual | F5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.W5a2KitFixesTest | app/src/test/java/com/scanwhirl/app/ui/kit/W5a2KitFixesTest.kt | REGRESSION | render/visual | W5a | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.kit.W5aFoundationsTest | app/src/test/java/com/scanwhirl/app/ui/kit/W5aFoundationsTest.kt | BEHAVIOR | render/visual | W5a | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.pagegrid.J5OrganizeIntegrityTest | app/src/test/java/com/scanwhirl/app/ui/pagegrid/J5OrganizeIntegrityTest.kt | BEHAVIOR | pagegrid | J5 (inferred) | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.pagegrid.J5ReflowTest | app/src/test/java/com/scanwhirl/app/ui/pagegrid/J5ReflowTest.kt | BEHAVIOR | pagegrid | J5 (inferred) | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.pagegrid.PageGridAccessibilityTest | app/src/test/java/com/scanwhirl/app/ui/pagegrid/PageGridAccessibilityTest.kt | BEHAVIOR | pagegrid | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.pagegrid.PageGridCheckContrastTest | app/src/test/java/com/scanwhirl/app/ui/pagegrid/PageGridCheckContrastTest.kt | BEHAVIOR | pagegrid | N3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.pagegrid.PageThumbFastBindTest | app/src/test/java/com/scanwhirl/app/ui/pagegrid/PageThumbFastBindTest.kt | BEHAVIOR | pagegrid | L5-1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.pagegrid.PageThumbLoaderTest | app/src/test/java/com/scanwhirl/app/ui/pagegrid/PageThumbLoaderTest.kt | BEHAVIOR | pagegrid | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.ImportLifecycleTest | app/src/test/java/com/scanwhirl/app/ui/protect/ImportLifecycleTest.kt | BEHAVIOR | tools | K1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.ImportProtectedPdfTest | app/src/test/java/com/scanwhirl/app/ui/protect/ImportProtectedPdfTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.ImportUnlockSheetTest | app/src/test/java/com/scanwhirl/app/ui/protect/ImportUnlockSheetTest.kt | BEHAVIOR | tools | X1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.LockFlowLocalizationTest | app/src/test/java/com/scanwhirl/app/ui/protect/LockFlowLocalizationTest.kt | BEHAVIOR | tools | K1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.LockToolsWiringTest | app/src/test/java/com/scanwhirl/app/ui/protect/LockToolsWiringTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.PasswordPrivacyTest | app/src/test/java/com/scanwhirl/app/ui/protect/PasswordPrivacyTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.ProtectHostActivity | app/src/test/java/com/scanwhirl/app/ui/protect/ProtectHostActivity.kt | SUPPORT | tools | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ui.protect.ProtectPolicyTest | app/src/test/java/com/scanwhirl/app/ui/protect/ProtectPolicyTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.ProtectSheetFixTextTest | app/src/test/java/com/scanwhirl/app/ui/protect/ProtectSheetFixTextTest.kt | REGRESSION | tools | H3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.ProtectSheetSecurityTest | app/src/test/java/com/scanwhirl/app/ui/protect/ProtectSheetSecurityTest.kt | BEHAVIOR | tools | K1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.ProtectSheetTest | app/src/test/java/com/scanwhirl/app/ui/protect/ProtectSheetTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.R3PickerEmptyTest | app/src/test/java/com/scanwhirl/app/ui/protect/R3PickerEmptyTest.kt | BEHAVIOR | tools | R3 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.UnlockSheetOffMainTest | app/src/test/java/com/scanwhirl/app/ui/protect/UnlockSheetOffMainTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.UnlockSheetPauseTest | app/src/test/java/com/scanwhirl/app/ui/protect/UnlockSheetPauseTest.kt | BEHAVIOR | tools | K1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.UnlockSheetTest | app/src/test/java/com/scanwhirl/app/ui/protect/UnlockSheetTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.VaultPasswordsWiringTest | app/src/test/java/com/scanwhirl/app/ui/protect/VaultPasswordsWiringTest.kt | BEHAVIOR | vault | L2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.protect.W6PickerPilotTest | app/src/test/java/com/scanwhirl/app/ui/protect/W6PickerPilotTest.kt | BEHAVIOR | tools | W6 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.qr.QrActivityTest | app/src/test/java/com/scanwhirl/app/ui/qr/QrActivityTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.qr.QrContentTest | app/src/test/java/com/scanwhirl/app/ui/qr/QrContentTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.qr.QrFailureCopyTest | app/src/test/java/com/scanwhirl/app/ui/qr/QrFailureCopyTest.kt | BEHAVIOR | tools | S3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.qr.QrHistoryTest | app/src/test/java/com/scanwhirl/app/ui/qr/QrHistoryTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.qr.QrToolLauncherTest | app/src/test/java/com/scanwhirl/app/ui/qr/QrToolLauncherTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.qr.Sec1QrPrivacyTest | app/src/test/java/com/scanwhirl/app/ui/qr/Sec1QrPrivacyTest.kt | BEHAVIOR | tools | Sec1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.render.J5RenderTest | app/src/test/java/com/scanwhirl/app/ui/render/J5RenderTest.kt | VISUAL-GATE | render/visual | J5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.render.ReadLabelClipTest | app/src/test/java/com/scanwhirl/app/ui/render/ReadLabelClipTest.kt | BEHAVIOR | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.render.RenderDeterminismTest | app/src/test/java/com/scanwhirl/app/ui/render/RenderDeterminismTest.kt | VISUAL-GATE | render/visual | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.render.RenderMatrix | app/src/test/java/com/scanwhirl/app/ui/render/RenderMatrix.kt | SUPPORT | render/visual | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ui.render.UiInvariants | app/src/test/java/com/scanwhirl/app/ui/render/UiInvariants.kt | SUPPORT | render/visual | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ui.render.UiInvariantsControlTest | app/src/test/java/com/scanwhirl/app/ui/render/UiInvariantsControlTest.kt | VISUAL-GATE | render/visual | — | — | unit | KEEP | 1 | negative control — keep; proves the harness can fail (§2.3) |
| com.scanwhirl.app.ui.render.W5bScreensRenderTest | app/src/test/java/com/scanwhirl/app/ui/render/W5bScreensRenderTest.kt | VISUAL-GATE | render/visual | W5b | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.CategoryRetirementTest | app/src/test/java/com/scanwhirl/app/ui/shell/CategoryRetirementTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.HomeAllChipFixTextTest | app/src/test/java/com/scanwhirl/app/ui/shell/HomeAllChipFixTextTest.kt | REGRESSION | shell | H8 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.HomeBackgroundFixHomeTest | app/src/test/java/com/scanwhirl/app/ui/shell/HomeBackgroundFixHomeTest.kt | REGRESSION | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.HomeLargeFontEnTest | app/src/test/java/com/scanwhirl/app/ui/shell/HomeLargeFontTest.kt | BEHAVIOR | shell | T23-FIX | com.scanwhirl.app.ui.shell.HomeLargeFontBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.HomeLargeFontHiTest | app/src/test/java/com/scanwhirl/app/ui/shell/HomeLargeFontTest.kt | BEHAVIOR | shell | H2 | com.scanwhirl.app.ui.shell.HomeLargeFontBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.ImportFailureWordingHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/ImportFailureWordingTest.kt | BEHAVIOR | shell | H2-5 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ImportFailureWordingTest | app/src/test/java/com/scanwhirl/app/ui/shell/ImportFailureWordingTest.kt | BEHAVIOR | shell | H2-5 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.LibraryCreateSheetTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryCreateSheetTest.kt | BEHAVIOR | shell | B1-LIBRARY | — | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.LibraryFirstScreen640EnTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryFirstScreen640Test.kt | BEHAVIOR | shell | — | com.scanwhirl.app.ui.shell.LibraryFirstScreen640Base | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.LibraryFirstScreen640HiTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryFirstScreen640Test.kt | BEHAVIOR | shell | — | com.scanwhirl.app.ui.shell.LibraryFirstScreen640Base | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.LibraryFirstScreenEnTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryFirstScreenTest.kt | BEHAVIOR | shell | B1-LIBRARY | com.scanwhirl.app.ui.shell.LibraryFirstScreenBase | unit | KEEP | 2 | variant: En |
| com.scanwhirl.app.ui.shell.LibraryFirstScreenHiTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryFirstScreenTest.kt | BEHAVIOR | shell | B1-LIBRARY | com.scanwhirl.app.ui.shell.LibraryFirstScreenBase | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.LibraryFolderAccessHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryFolderAccessHindiTest.kt | BEHAVIOR | shell | W4 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.LibraryFolderAccessTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryFolderAccessTest.kt | BEHAVIOR | shell | W4 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.LibraryL1LibTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryL1LibTest.kt | BEHAVIOR | shell | LibraryL1 (inferred) | — | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.LibraryListCraftTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryListCraftTest.kt | BEHAVIOR | shell | X2 | — | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.LibraryMetaOffMainTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryMetaOffMainTest.kt | BEHAVIOR | shell | C05 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.LibraryOrganisationTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryOrganisationTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.LibraryRailMetaFitTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryRailMetaFitTest.kt | VISUAL-GATE | shell | F2 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.LibraryRowActionsHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryRowActionsHindiTest.kt | BEHAVIOR | shell | B5 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.LibraryRowActionsTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryRowActionsTest.kt | BEHAVIOR | shell | B5 | — | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.LibraryTagsOffMainTest | app/src/test/java/com/scanwhirl/app/ui/shell/LibraryTagsOffMainTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.MeRecoveryReachTest | app/src/test/java/com/scanwhirl/app/ui/shell/MeRecoveryReachTest.kt | BEHAVIOR | shell | W8 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.MeRowFitTest | app/src/test/java/com/scanwhirl/app/ui/shell/MeRowFitTest.kt | VISUAL-GATE | settings | F2 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.P2ProHonestyTest | app/src/test/java/com/scanwhirl/app/ui/shell/P2ProHonestyTest.kt | BEHAVIOR | pro | P2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.PhotoImportTest | app/src/test/java/com/scanwhirl/app/ui/shell/PhotoImportTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ProAnimationTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProAnimationTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.ProCopyDietRolesTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProCopyDietRolesTest.kt | BEHAVIOR | pro | PRO2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.ProCountTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProCountTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.ProFreeChipsEnTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProFreeChipsTest.kt | BEHAVIOR | pro | B2-M4 | com.scanwhirl.app.ui.shell.ProFreeChipsBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.shell.ProFreeChipsHiTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProFreeChipsTest.kt | BEHAVIOR | pro | B2-M4 | com.scanwhirl.app.ui.shell.ProFreeChipsBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.shell.ProHeadlineFitTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProHeadlineFitTest.kt | VISUAL-GATE | pro | F2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.ProPriceFallbackTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProPriceFallbackTest.kt | BEHAVIOR | pro | — | — | unit | MERGE→one price-state class | 1 | §4D Pro-price split — merge into one price-state class, keep PRC-001 matrix |
| com.scanwhirl.app.ui.shell.ProPriceTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProPriceTest.kt | BEHAVIOR | pro | — | — | unit | MERGE→one price-state class | 1 | §4D Pro-price split — merge into one price-state class, keep PRC-001 matrix |
| com.scanwhirl.app.ui.shell.ProPriceUnavailableTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProPriceUnavailableTest.kt | BEHAVIOR | pro | PRO2 | — | unit | MERGE→one price-state class | 1 | §4D Pro-price split — merge into one price-state class, keep PRC-001 matrix |
| com.scanwhirl.app.ui.shell.ProStateTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProStateTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.ProToolsExpandTest | app/src/test/java/com/scanwhirl/app/ui/shell/ProToolsExpandTest.kt | BEHAVIOR | pro | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.QuickTileLabelBoundsEnTest | app/src/test/java/com/scanwhirl/app/ui/shell/QuickTileLabelBoundsTest.kt | VISUAL-GATE | shell | — | com.scanwhirl.app.ui.shell.QuickTileLabelBoundsBase | unit | KEEP | 2 | variant: En |
| com.scanwhirl.app.ui.shell.QuickTileLabelBoundsHiTest | app/src/test/java/com/scanwhirl/app/ui/shell/QuickTileLabelBoundsTest.kt | VISUAL-GATE | shell | — | com.scanwhirl.app.ui.shell.QuickTileLabelBoundsBase | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.QuickToolsFixUiTest | app/src/test/java/com/scanwhirl/app/ui/shell/QuickToolsFixUiTest.kt | REGRESSION | shell | F6 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.S1StartupResumeTest | app/src/test/java/com/scanwhirl/app/ui/shell/S1StartupResumeTest.kt | BEHAVIOR | shell | S1 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.S2ProScreenOwnedPriceTest | app/src/test/java/com/scanwhirl/app/ui/shell/S2ProScreenOwnedPriceTest.kt | BEHAVIOR | pro | S2 | — | unit | MERGE→one price-state class | 1 | §4D Pro-price split — merge into one price-state class, keep PRC-001 matrix |
| com.scanwhirl.app.ui.shell.SearchSnippetHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/SearchSnippetHindiTest.kt | BEHAVIOR | shell | T28 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.SearchSnippetTest | app/src/test/java/com/scanwhirl/app/ui/shell/SearchSnippetTest.kt | BEHAVIOR | shell | T28 | — | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.SelectionBarPinTest | app/src/test/java/com/scanwhirl/app/ui/shell/SelectionBarPinTest.kt | BEHAVIOR | shell | T32 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.SettingsSwitchTargetTest | app/src/test/java/com/scanwhirl/app/ui/shell/SettingsSwitchTargetTest.kt | BEHAVIOR | settings | T32 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.Sh1ReviewFixTest | app/src/test/java/com/scanwhirl/app/ui/shell/Sh1ReviewFixTest.kt | REGRESSION | shell | Sh1 (inferred) | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.Sh1ShellSettingsFixTest | app/src/test/java/com/scanwhirl/app/ui/shell/Sh1ShellSettingsFixTest.kt | REGRESSION | settings | Sh1 (inferred) | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ShellKeyboardInsetFixImeTest | app/src/test/java/com/scanwhirl/app/ui/shell/ShellKeyboardInsetFixImeTest.kt | REGRESSION | shell | A6 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ShellLookTest | app/src/test/java/com/scanwhirl/app/ui/shell/ShellLookTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.ShellProGateTest | app/src/test/java/com/scanwhirl/app/ui/shell/ShellProGateTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.ShellQaFixesTest | app/src/test/java/com/scanwhirl/app/ui/shell/ShellQaFixesTest.kt | REGRESSION | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ShellResumeLayoutTest | app/src/test/java/com/scanwhirl/app/ui/shell/ShellResumeLayoutTest.kt | BEHAVIOR | shell | D2 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ShellScreenTest | app/src/test/java/com/scanwhirl/app/ui/shell/ShellScreenTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.StartupRecoveryTest | app/src/test/java/com/scanwhirl/app/ui/shell/StartupRecoveryTest.kt | BEHAVIOR | shell | — | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.T1RecentToolsHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/T1RecentToolsTest.kt | BEHAVIOR | shell | T1 | com.scanwhirl.app.ui.shell.T1RecentToolsBase | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.T1RecentToolsNarrowTest | app/src/test/java/com/scanwhirl/app/ui/shell/T1RecentToolsTest.kt | BEHAVIOR | shell | T1 | com.scanwhirl.app.ui.shell.T1RecentToolsBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.T1RecentToolsTest | app/src/test/java/com/scanwhirl/app/ui/shell/T1RecentToolsTest.kt | BEHAVIOR | shell | T1 | com.scanwhirl.app.ui.shell.T1RecentToolsBase | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.T2ToolsGridHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/T2ToolsGridTest.kt | BEHAVIOR | shell | T2 | com.scanwhirl.app.ui.shell.T2ToolsGridBase | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.T2ToolsGridNarrowHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/T2ToolsGridTest.kt | BEHAVIOR | shell | T2 | com.scanwhirl.app.ui.shell.T2ToolsGridBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.T2ToolsGridNarrowTest | app/src/test/java/com/scanwhirl/app/ui/shell/T2ToolsGridTest.kt | BEHAVIOR | shell | T2 | com.scanwhirl.app.ui.shell.T2ToolsGridBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.T2ToolsGridTest | app/src/test/java/com/scanwhirl/app/ui/shell/T2ToolsGridTest.kt | BEHAVIOR | shell | T2 | com.scanwhirl.app.ui.shell.T2ToolsGridBase | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ThemeToggleTest | app/src/test/java/com/scanwhirl/app/ui/shell/ThemeToggleTest.kt | BEHAVIOR | shell | I5 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ToolsDensityTest | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsLookTest.kt | BEHAVIOR | shell | T1 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ToolsHubB3Font200Test | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsHubB3Test.kt | BEHAVIOR | shell | ToolsHubB3 (inferred) | com.scanwhirl.app.ui.shell.ToolsHubB3Base | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.ToolsHubB3HindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsHubB3Test.kt | BEHAVIOR | shell | ToolsHubB3 (inferred) | com.scanwhirl.app.ui.shell.ToolsHubB3Base | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.ToolsHubB3NarrowTest | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsHubB3Test.kt | BEHAVIOR | shell | ToolsHubB3 (inferred) | com.scanwhirl.app.ui.shell.ToolsHubB3Base | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.ToolsHubB3Small24Test | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsHubB3Test.kt | BEHAVIOR | shell | ToolsHubB3 (inferred) | com.scanwhirl.app.ui.shell.ToolsHubB3Base | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.ToolsHubB3Test | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsHubB3Test.kt | BEHAVIOR | shell | ToolsHubB3 (inferred) | com.scanwhirl.app.ui.shell.ToolsHubB3Base | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.ToolsHubColumns360Test | app/src/test/java/com/scanwhirl/app/ui/shell/T2ToolsGridTest.kt | BEHAVIOR | shell | T1 | com.scanwhirl.app.ui.shell.ToolsHubColumnsBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.ToolsHubColumns412Test | app/src/test/java/com/scanwhirl/app/ui/shell/T2ToolsGridTest.kt | BEHAVIOR | shell | T1 | com.scanwhirl.app.ui.shell.ToolsHubColumnsBase | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.ToolsHubTestSupport | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsHubTestSupport.kt | SUPPORT | shell | T1 | — | unit | KEEP | 2 | zero-test support/harness file (not in 747); top-level functions only (no column-0 class) |
| com.scanwhirl.app.ui.shell.ToolsJobsHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsJobsTest.kt | BEHAVIOR | shell | B4-TOOLS | com.scanwhirl.app.ui.shell.ToolsJobsBase | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution); variant: Hi |
| com.scanwhirl.app.ui.shell.ToolsJobsTest | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsJobsTest.kt | BEHAVIOR | shell | B4-TOOLS | com.scanwhirl.app.ui.shell.ToolsJobsBase | unit | KEEP | 2 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.shell.ToolsLookHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsLookTest.kt | BEHAVIOR | shell | T1 | com.scanwhirl.app.ui.shell.ToolsLookBase | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.ToolsLookTest | app/src/test/java/com/scanwhirl/app/ui/shell/ToolsLookTest.kt | BEHAVIOR | shell | T1 | com.scanwhirl.app.ui.shell.ToolsLookBase | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.TrashEntryPointsFixTest | app/src/test/java/com/scanwhirl/app/ui/shell/TrashEntryPointsFixTest.kt | REGRESSION | shell | T27-FIX | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.TrashSnackbarAnchorTest | app/src/test/java/com/scanwhirl/app/ui/shell/TrashSnackbarAnchorTest.kt | BEHAVIOR | shell | T40-FIX | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.TrashUndoWindowTest | app/src/test/java/com/scanwhirl/app/ui/shell/TrashUndoWindowTest.kt | BEHAVIOR | shell | T32 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.TrashWordingTest | app/src/test/java/com/scanwhirl/app/ui/shell/TrashWordingTest.kt | BEHAVIOR | shell | T32 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.U4QuickToolsEnTest | app/src/test/java/com/scanwhirl/app/ui/shell/U4QuickToolsTest.kt | BEHAVIOR | shell | U4 (inferred) | com.scanwhirl.app.ui.shell.U4QuickToolsBase | unit | KEEP | 2 | variant: En |
| com.scanwhirl.app.ui.shell.U4QuickToolsHiTest | app/src/test/java/com/scanwhirl/app/ui/shell/U4QuickToolsTest.kt | BEHAVIOR | shell | U4 (inferred) | com.scanwhirl.app.ui.shell.U4QuickToolsBase | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.VaultScreenFixTextTest | app/src/test/java/com/scanwhirl/app/ui/shell/VaultScreenFixTextTest.kt | REGRESSION | vault | H10 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.shell.W7CreateImportRoutingTest | app/src/test/java/com/scanwhirl/app/ui/shell/W7CreateToolsTest.kt | REGRESSION | shell | W7 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.W7CreateNarrowTest | app/src/test/java/com/scanwhirl/app/ui/shell/W7CreateToolsTest.kt | REGRESSION | shell | W7 | — | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.W7ToolsExpansionTest | app/src/test/java/com/scanwhirl/app/ui/shell/W7CreateToolsTest.kt | REGRESSION | shell | W7 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.W7ToolsNarrowTest | app/src/test/java/com/scanwhirl/app/ui/shell/W7CreateToolsTest.kt | REGRESSION | shell | W7 | — | unit | MERGE→RenderMatrix variants | 2 | §4F hub width/font variant — collapse into RenderMatrix variants on the redesigned hub; keep En/Hi behaviour subclasses |
| com.scanwhirl.app.ui.shell.W7ToolsSearchVisibilityTest | app/src/test/java/com/scanwhirl/app/ui/shell/W7CreateToolsTest.kt | REGRESSION | shell | W7 | — | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.shell.W7ToolsStateHindiTest | app/src/test/java/com/scanwhirl/app/ui/shell/W7CreateToolsTest.kt | REGRESSION | shell | W7 | com.scanwhirl.app.ui.shell.W7ToolsStateBase | unit | KEEP | 2 | variant: Hi |
| com.scanwhirl.app.ui.shell.W7ToolsStateTest | app/src/test/java/com/scanwhirl/app/ui/shell/W7CreateToolsTest.kt | REGRESSION | shell | W7 | com.scanwhirl.app.ui.shell.W7ToolsStateBase | unit | KEEP | 2 |  |
| com.scanwhirl.app.ui.stamp.C1RedactionFindTest | app/src/test/java/com/scanwhirl/app/ui/stamp/C1RedactionFindTest.kt | BEHAVIOR | stamp | C1 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.C1SaveTimeoutTest | app/src/test/java/com/scanwhirl/app/ui/stamp/C1SaveTimeoutTest.kt | BEHAVIOR | stamp | C1 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.G3EditorFixesTest | app/src/test/java/com/scanwhirl/app/ui/stamp/G3EditorFixesTest.kt | REGRESSION | stamp | G3 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.J34HarmTest | app/src/test/java/com/scanwhirl/app/ui/stamp/J34HarmTest.kt | BEHAVIOR | stamp | J34 (inferred) | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.J34TestFlow | app/src/test/java/com/scanwhirl/app/ui/stamp/J34TestFlow.kt | SUPPORT | stamp | J34 (inferred) | — | unit | KEEP | 4 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ui.stamp.MoreSheetLayoutTest | app/src/test/java/com/scanwhirl/app/ui/stamp/MoreSheetLayoutTest.kt | VISUAL-GATE | stamp | — | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.RedactFindHonestyTest | app/src/test/java/com/scanwhirl/app/ui/stamp/RedactFindHonestyTest.kt | BEHAVIOR | stamp | — | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.ReviewReachabilityTest | app/src/test/java/com/scanwhirl/app/ui/stamp/ReviewReachabilityTest.kt | BEHAVIOR | stamp | ST2 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.SensitiveFindUiTest | app/src/test/java/com/scanwhirl/app/ui/stamp/SensitiveFindUiTest.kt | BEHAVIOR | stamp | — | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.SignatureDeleteTest | app/src/test/java/com/scanwhirl/app/ui/stamp/SignatureDeleteTest.kt | BEHAVIOR | stamp | L5 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.SignatureSheetFixUiTest | app/src/test/java/com/scanwhirl/app/ui/stamp/SignatureSheetFixUiTest.kt | REGRESSION | stamp | F14 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampCanvasAccessibilityTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampCanvasAccessibilityTest.kt | BEHAVIOR | stamp | — | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampCanvasRotationTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampCanvasRotationTest.kt | BEHAVIOR | stamp | E3 | — | unit | KEEP | 4 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.stamp.StampChromeLayoutTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampChromeLayoutTest.kt | VISUAL-GATE | stamp | ST1 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampEditorActivityTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampEditorActivityTest.kt | BEHAVIOR | stamp | L5 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampEditorFormatBarTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampEditorFormatBarTest.kt | BEHAVIOR | stamp | T2 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampEditorRecreateTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampEditorRecreateTest.kt | BEHAVIOR | stamp | H5-1 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampEditorStatePersistTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampEditorStatePersistTest.kt | BEHAVIOR | stamp | H5-1 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampEditorStateTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampEditorStateTest.kt | BEHAVIOR | stamp | L5 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampGestureUndoTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampGestureUndoTest.kt | BEHAVIOR | stamp | E1 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampImportTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampImportTest.kt | BEHAVIOR | stamp | — | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampSavingBackTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampSavingBackTest.kt | BEHAVIOR | stamp | E1 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampToolLauncherTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampToolLauncherTest.kt | BEHAVIOR | stamp | L5 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.stamp.StampToolWiringTest | app/src/test/java/com/scanwhirl/app/ui/stamp/StampToolWiringTest.kt | BEHAVIOR | stamp | L5 | — | unit | KEEP | 4 |  |
| com.scanwhirl.app.ui.tools.BatchProtectSheetSecureTest | app/src/test/java/com/scanwhirl/app/ui/tools/BatchProtectSheetSecureTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.BatchUiTest | app/src/test/java/com/scanwhirl/app/ui/tools/BatchUiTest.kt | BEHAVIOR | tools | L1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.BusinessCardFlowTest | app/src/test/java/com/scanwhirl/app/ui/tools/BusinessCardFlowTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.CompressCp1DecimalRedTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressCp1WordingRedTest.kt | REGRESSION | tools | CP1 | — | unit | MERGE→review | 2 | §4H compress wording/honesty review — retire only asserts pinned to superseded copy; keep honesty/decimal behaviour |
| com.scanwhirl.app.ui.tools.CompressCp1EnglishWordingRedTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressCp1WordingRedTest.kt | REGRESSION | tools | CP1 | — | unit | MERGE→review | 2 | §4H compress wording/honesty review — retire only asserts pinned to superseded copy; keep honesty/decimal behaviour |
| com.scanwhirl.app.ui.tools.CompressCp1HindiWordingRedTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressCp1WordingRedTest.kt | REGRESSION | tools | CP1 | — | unit | MERGE→review | 2 | §4H compress wording/honesty review — retire only asserts pinned to superseded copy; keep honesty/decimal behaviour |
| com.scanwhirl.app.ui.tools.CompressCp1HonestyEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressCp1HonestyTest.kt | BEHAVIOR | tools | CP1 | com.scanwhirl.app.ui.tools.CompressCp1HonestyBase | unit | MERGE→review | 2 | §4H compress wording/honesty review — retire only asserts pinned to superseded copy; keep honesty/decimal behaviour; variant: En |
| com.scanwhirl.app.ui.tools.CompressCp1HonestyHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressCp1HonestyTest.kt | BEHAVIOR | tools | CP1 | com.scanwhirl.app.ui.tools.CompressCp1HonestyBase | unit | MERGE→review | 2 | §4H compress wording/honesty review — retire only asserts pinned to superseded copy; keep honesty/decimal behaviour; variant: Hi |
| com.scanwhirl.app.ui.tools.CompressModeSheetEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressModeSheetTest.kt | BEHAVIOR | tools | B3 | com.scanwhirl.app.ui.tools.CompressModeSheetBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.tools.CompressModeSheetHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressModeSheetTest.kt | BEHAVIOR | tools | B3 | com.scanwhirl.app.ui.tools.CompressModeSheetBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.CompressResultFlowTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressResultFlowTest.kt | BEHAVIOR | tools | B2-M2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.CompressResultHindiWordingTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressResultHonestyTest.kt | BEHAVIOR | tools | B3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.CompressResultHonestyEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressResultHonestyTest.kt | BEHAVIOR | tools | B3 | com.scanwhirl.app.ui.tools.CompressResultHonestyBase | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution); variant: En |
| com.scanwhirl.app.ui.tools.CompressResultHonestyHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressResultHonestyTest.kt | BEHAVIOR | tools | B3 | com.scanwhirl.app.ui.tools.CompressResultHonestyBase | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution); variant: Hi |
| com.scanwhirl.app.ui.tools.CompressSetSheetEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressSetSheetTest.kt | BEHAVIOR | tools | W2 | com.scanwhirl.app.ui.tools.CompressSetSheetBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.tools.CompressSetSheetHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressSetSheetTest.kt | BEHAVIOR | tools | W2 | com.scanwhirl.app.ui.tools.CompressSetSheetBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.CompressSheetTargetEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressSheetTargetTest.kt | BEHAVIOR | tools | B2-M3 | com.scanwhirl.app.ui.tools.CompressSheetTargetBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.tools.CompressSheetTargetHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressSheetTargetTest.kt | BEHAVIOR | tools | B2-M3 | com.scanwhirl.app.ui.tools.CompressSheetTargetBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.CompressTargetParseTest | app/src/test/java/com/scanwhirl/app/ui/tools/CompressTargetParseTest.kt | BEHAVIOR | tools | W2 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.tools.ContactIntentsTest | app/src/test/java/com/scanwhirl/app/ui/tools/ContactIntentsTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.CopyDietRsEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/CopyDietRsTest.kt | BEHAVIOR | tools | S14 | com.scanwhirl.app.ui.tools.CopyDietRsBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.tools.CopyDietRsHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/CopyDietRsTest.kt | BEHAVIOR | tools | S14 | com.scanwhirl.app.ui.tools.CopyDietRsBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.DesignFix6UiTest | app/src/test/java/com/scanwhirl/app/ui/tools/DesignFix6UiTest.kt | REGRESSION | tools | DesignFix6 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ExportHonestWordUiTest | app/src/test/java/com/scanwhirl/app/ui/tools/ExportHonestWordUiTest.kt | BEHAVIOR | tools | T37-EXPORT | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ExportResultBackLabelTest | app/src/test/java/com/scanwhirl/app/ui/tools/ExportResultBackLabelTest.kt | BEHAVIOR | tools | B2-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ExportResultLibraryFixResultTest | app/src/test/java/com/scanwhirl/app/ui/tools/ExportResultLibraryFixResultTest.kt | REGRESSION | tools | H7 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.IdCardCropFixIdCropTest | app/src/test/java/com/scanwhirl/app/ui/tools/IdCardCropFixIdCropTest.kt | REGRESSION | tools | A4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.IdCardFixFlowTest | app/src/test/java/com/scanwhirl/app/ui/tools/IdCardFixFlowTest.kt | REGRESSION | tools | F1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.IdCardFlowTest | app/src/test/java/com/scanwhirl/app/ui/tools/IdCardFlowTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.IdCardPreviewFixIdCropTest | app/src/test/java/com/scanwhirl/app/ui/tools/IdCardPreviewFixIdCropTest.kt | REGRESSION | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.IdCardSetupFixUiTest | app/src/test/java/com/scanwhirl/app/ui/tools/IdCardSetupFixUiTest.kt | REGRESSION | tools | X3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.LockedSourceConsentTest | app/src/test/java/com/scanwhirl/app/ui/tools/LockedSourceConsentTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.LockedSourceTest | app/src/test/java/com/scanwhirl/app/ui/tools/LockedSourceTest.kt | BEHAVIOR | tools | L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.NameValidationCoTest | app/src/test/java/com/scanwhirl/app/ui/tools/NameValidationCoTest.kt | BEHAVIOR | tools | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.O1ExcelNoTablesUiTest | app/src/test/java/com/scanwhirl/app/ui/tools/O1ExcelNoTablesUiTest.kt | BEHAVIOR | tools | O1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.O1OfficeResultNoteTest | app/src/test/java/com/scanwhirl/app/ui/tools/O1OfficeResultNoteTest.kt | BEHAVIOR | tools | O1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.PdfAPickerPilotTest | app/src/test/java/com/scanwhirl/app/ui/tools/PdfAPickerPilotTest.kt | REGRESSION | tools | W6 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.PdfAUndoKeepsSourceTest | app/src/test/java/com/scanwhirl/app/ui/tools/PdfAUndoKeepsSourceTest.kt | BEHAVIOR | tools | P0 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.PdfImportSheetsTest | app/src/test/java/com/scanwhirl/app/ui/tools/PdfImportSheetsTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.Polish1HindiToolsRenderTest | app/src/test/java/com/scanwhirl/app/ui/tools/Polish1HindiToolsRenderTest.kt | VISUAL-GATE | tools | Polish1 (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified |
| com.scanwhirl.app.ui.tools.Polish1PagesRenderTest | app/src/test/java/com/scanwhirl/app/ui/tools/Polish1PagesRenderTest.kt | VISUAL-GATE | tools | Polish1 (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified |
| com.scanwhirl.app.ui.tools.Polish1ProHeaderRenderTest | app/src/test/java/com/scanwhirl/app/ui/tools/Polish1ProHeaderRenderTest.kt | VISUAL-GATE | pro | Polish1 (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified |
| com.scanwhirl.app.ui.tools.ProtectedPdfPlannedTest | app/src/test/java/com/scanwhirl/app/ui/tools/ProtectedPdfPlannedTest.kt | BEHAVIOR | tools | L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ResultAlsoSaveTest | app/src/test/java/com/scanwhirl/app/ui/tools/ResultAlsoSaveTest.kt | BEHAVIOR | tools | T05-RESULT | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ResultFileCardTest | app/src/test/java/com/scanwhirl/app/ui/tools/ResultFileCardTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ResultLocationSafetyTest | app/src/test/java/com/scanwhirl/app/ui/tools/ResultLocationSafetyTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ResultNameTest | app/src/test/java/com/scanwhirl/app/ui/tools/ResultNameTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ResultRedesignRs360Test | app/src/test/java/com/scanwhirl/app/ui/tools/ResultRedesignRsTest.kt | BEHAVIOR | tools | B2 | com.scanwhirl.app.ui.tools.ResultRedesignRsBase | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ResultRedesignRs411Test | app/src/test/java/com/scanwhirl/app/ui/tools/ResultRedesignRsTest.kt | BEHAVIOR | tools | B2 | com.scanwhirl.app.ui.tools.ResultRedesignRsBase | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ResultRedesignRsHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/ResultRedesignRsTest.kt | BEHAVIOR | tools | B2 | com.scanwhirl.app.ui.tools.ResultRedesignRsBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.RsReviewSafetyHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/RsReviewSafetyTest.kt | BEHAVIOR | tools | — | com.scanwhirl.app.ui.tools.RsReviewSafetyTest | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.RsReviewSafetyTest | app/src/test/java/com/scanwhirl/app/ui/tools/RsReviewSafetyTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.SaveStoragePermissionTest | app/src/test/java/com/scanwhirl/app/ui/tools/SaveStoragePermissionTest.kt | BEHAVIOR | tools | F7-SAVE | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ShowInLibraryTest | app/src/test/java/com/scanwhirl/app/ui/tools/ShowInLibraryTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1BatchDataSafetyTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1BatchDataSafetyTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1BatchRequestedIdsTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1BatchRequestedIdsTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1BusinessCardRotationTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1BusinessCardRotationTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1CaptureCacheCleanupTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1CaptureCacheCleanupTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1CaptureCacheWriteTimingTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1CaptureCacheWriteTimingTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1CaptureSweepAgeTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1CaptureSweepAgeTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1ContactIntentsTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1ContactIntentsTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1IdCardBackFirstTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1IdCardBackFirstTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1IdCardCaptureTimeWriteTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1IdCardCaptureTimeWriteTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T1PassportDataSafetyTest | app/src/test/java/com/scanwhirl/app/ui/tools/T1PassportDataSafetyTest.kt | BEHAVIOR | tools | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.T2IdCardCropRaceTest | app/src/test/java/com/scanwhirl/app/ui/tools/T2IdCardCropRaceTest.kt | BEHAVIOR | tools | T2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolCopyDraftTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolCopyDraftTest.kt | BEHAVIOR | tools | H3-4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolEntryStatesTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolEntryStatesTest.kt | BEHAVIOR | tools | F2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolResultCompareEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolResultCompareTest.kt | BEHAVIOR | tools | — | com.scanwhirl.app.ui.tools.ToolResultCompareBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.tools.ToolResultCompareHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolResultCompareTest.kt | BEHAVIOR | tools | — | com.scanwhirl.app.ui.tools.ToolResultCompareBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.ToolResultSaveAsTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolResultSaveAsTest.kt | BEHAVIOR | tools | F7-SAVE | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolResultShareFixShareTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolResultShareFixShareTest.kt | REGRESSION | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolResultShareGateTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolResultShareGateTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolSetupContinueFixTextTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupContinueFixTextTest.kt | REGRESSION | tools | H13 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolSetupNameCoTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupNameCoTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolSetupOffMainTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupOffMainTest.kt | BEHAVIOR | tools | C07 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolSetupPagesByRangeOutcomeTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupPagesByRangeOutcomeTest.kt | BEHAVIOR | tools | R1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolSetupPickerUiTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupPickerUiTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.tools.ToolSetupProGateTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupProGateTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolSetupRangeFieldOverlapTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupRangeFieldOverlapTest.kt | REGRESSION | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolSetupRecreateTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolSetupRecreateTest.kt | BEHAVIOR | tools | H5-2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolsPluralsTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolsPluralsTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.ToolsUiTest | app/src/test/java/com/scanwhirl/app/ui/tools/ToolsUiTest.kt | BEHAVIOR | tools | L4 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.tools.U4CopyIconsEnTest | app/src/test/java/com/scanwhirl/app/ui/tools/U4CopyIconsTest.kt | BEHAVIOR | tools | U4 (inferred) | com.scanwhirl.app.ui.tools.U4CopyIconsBase | unit | KEEP | 1 | variant: En |
| com.scanwhirl.app.ui.tools.U4CopyIconsHiTest | app/src/test/java/com/scanwhirl/app/ui/tools/U4CopyIconsTest.kt | BEHAVIOR | tools | U4 (inferred) | com.scanwhirl.app.ui.tools.U4CopyIconsBase | unit | KEEP | 1 | variant: Hi |
| com.scanwhirl.app.ui.tools.linkindex.LinkIndexActivityTest | app/src/test/java/com/scanwhirl/app/ui/tools/linkindex/LinkIndexActivityTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitEn360Test | app/src/test/java/com/scanwhirl/app/ui/tools/linkindex/LinkIndexFontFitTest.kt | VISUAL-GATE | tools | — | com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitBase | unit | KEEP | 1 | variant: En360 |
| com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitEn411Test | app/src/test/java/com/scanwhirl/app/ui/tools/linkindex/LinkIndexFontFitTest.kt | VISUAL-GATE | tools | — | com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitBase | unit | KEEP | 1 | variant: En411 |
| com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitHi360Test | app/src/test/java/com/scanwhirl/app/ui/tools/linkindex/LinkIndexFontFitTest.kt | VISUAL-GATE | tools | — | com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitBase | unit | KEEP | 1 | variant: Hi360 |
| com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitHi411Test | app/src/test/java/com/scanwhirl/app/ui/tools/linkindex/LinkIndexFontFitTest.kt | VISUAL-GATE | tools | — | com.scanwhirl.app.ui.tools.linkindex.LinkIndexFontFitBase | unit | KEEP | 1 | variant: Hi411 |
| com.scanwhirl.app.ui.tools.linkindex.LinkIndexPageStripFixTest | app/src/test/java/com/scanwhirl/app/ui/tools/linkindex/LinkIndexPageStripFixTest.kt | REGRESSION | tools | R07 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.linkindex.LinkIndexStringsTest | app/src/test/java/com/scanwhirl/app/ui/tools/linkindex/LinkIndexStringsTest.kt | BEHAVIOR | tools | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.tools.resultauthority.ResultDiscardAuthorityTest | app/src/test/java/com/scanwhirl/app/ui/tools/resultauthority/ResultDiscardAuthorityTest.kt | BEHAVIOR | tools | Task04 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.vault.VaultActivityTest | app/src/test/java/com/scanwhirl/app/ui/vault/VaultActivityTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ui.vault.VaultKdfThreadTest | app/src/test/java/com/scanwhirl/app/ui/vault/VaultKdfThreadTest.kt | BEHAVIOR | vault | C02 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ui.vault.VaultUnlockPolicyTest | app/src/test/java/com/scanwhirl/app/ui/vault/VaultUnlockPolicyTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.AadhaarMaskTest | app/src/test/java/com/scanwhirl/app/util/AadhaarMaskTest.kt | BEHAVIOR | util | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.AppLocaleTest | app/src/test/java/com/scanwhirl/app/util/AppLocaleTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.BookSplitEval | app/src/test/java/com/scanwhirl/app/util/BookSplitEval.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747); eval harness |
| com.scanwhirl.app.util.BookSplitExifTest | app/src/test/java/com/scanwhirl/app/util/BookSplitExifTest.kt | BEHAVIOR | util | G1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.BookSplitRealWorldTest | app/src/test/java/com/scanwhirl/app/util/BookSplitRealWorldTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.BookSplitTest | app/src/test/java/com/scanwhirl/app/util/BookSplitTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.BoundedCopyRegressionTest | app/src/test/java/com/scanwhirl/app/util/BoundedCopyRegressionTest.kt | REGRESSION | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.BoundedCopyTest | app/src/test/java/com/scanwhirl/app/util/BoundedCopyTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.CategoryLabelsTest | app/src/test/java/com/scanwhirl/app/util/CategoryLabelsTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.CategoryRulesTest | app/src/test/java/com/scanwhirl/app/util/CategoryRulesTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ClipboardPrivacyTest | app/src/test/java/com/scanwhirl/app/util/ClipboardPrivacyTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.CompressReadabilityTest | app/src/test/java/com/scanwhirl/app/util/CompressReadabilityTest.kt | BEHAVIOR | util | CP1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ContactParserTest | app/src/test/java/com/scanwhirl/app/util/ContactParserTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.D1UnitsConsistencyTest | app/src/test/java/com/scanwhirl/app/util/D1UnitsConsistencyTest.kt | BEHAVIOR | util | D1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.DecimalSizeSweepTest | app/src/test/java/com/scanwhirl/app/util/DecimalSizeSweepTest.kt | BEHAVIOR | util | CP1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.DeleteExportsTest | app/src/test/java/com/scanwhirl/app/util/DeleteExportsTest.kt | BEHAVIOR | util | T4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.DownloadSaverTest | app/src/test/java/com/scanwhirl/app/util/DownloadSaverTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.EmojiGuardTest | app/src/test/java/com/scanwhirl/app/util/EmojiGuardTest.kt | BEHAVIOR | util | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExportCommitSafetyTest | app/src/test/java/com/scanwhirl/app/util/ExportCommitSafetyTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExportHygieneTest | app/src/test/java/com/scanwhirl/app/util/ExportHygieneTest.kt | BEHAVIOR | util | T4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExportNamesReservedTest | app/src/test/java/com/scanwhirl/app/util/ExportNamesReservedTest.kt | BEHAVIOR | util | P2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExportNamesTest | app/src/test/java/com/scanwhirl/app/util/ExportNamesTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExportOwnershipTest | app/src/test/java/com/scanwhirl/app/util/ExportOwnershipTest.kt | BEHAVIOR | util | M07 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExportTransactionLegacyTest | app/src/test/java/com/scanwhirl/app/util/ExportTransactionLegacyTest.kt | BEHAVIOR | util | M06 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExportTransactionTest | app/src/test/java/com/scanwhirl/app/util/ExportTransactionTest.kt | BEHAVIOR | util | M06 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ExternalVerifyExport | app/src/test/java/com/scanwhirl/app/util/ExternalVerifyExport.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.FakeMediaStore | app/src/test/java/com/scanwhirl/app/util/FakeMediaStore.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.util.FixPickerManifestTest | app/src/test/java/com/scanwhirl/app/util/FixPickerManifestTest.kt | REGRESSION | util | C1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.HomeFilterTest | app/src/test/java/com/scanwhirl/app/util/HomeFilterTest.kt | BEHAVIOR | util | T3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ImageOrientationTest | app/src/test/java/com/scanwhirl/app/util/ImageOrientationTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ImageToolsTest | app/src/test/java/com/scanwhirl/app/util/ImageToolsTest.kt | BEHAVIOR | util | H2-8 | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.util.ImportFixtures | app/src/test/java/com/scanwhirl/app/util/ImportFixtures.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.util.InkExtractTest | app/src/test/java/com/scanwhirl/app/util/InkExtractTest.kt | BEHAVIOR | util | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.LinkIndexDetectorTest | app/src/test/java/com/scanwhirl/app/util/LinkIndexDetectorTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.LockedDocumentSearchPrivacyTest | app/src/test/java/com/scanwhirl/app/util/LockedDocumentSearchPrivacyTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.LongImageTest | app/src/test/java/com/scanwhirl/app/util/LongImageTest.kt | BEHAVIOR | util | E20 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.MalformedPdfTest | app/src/test/java/com/scanwhirl/app/util/MalformedPdfTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ManifestPrivacyTest | app/src/test/java/com/scanwhirl/app/util/ManifestPrivacyTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.O1OfficeXlsxDateTest | app/src/test/java/com/scanwhirl/app/util/O1OfficeXlsxDateTest.kt | BEHAVIOR | util | O1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.O1PptxNotesTest | app/src/test/java/com/scanwhirl/app/util/O1PptxNotesTest.kt | BEHAVIOR | util | O1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OcrCleanupTest | app/src/test/java/com/scanwhirl/app/util/OcrCleanupTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OcrEditorTest | app/src/test/java/com/scanwhirl/app/util/OcrEditorTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OcrEngineRecognizerReuseTest | app/src/test/java/com/scanwhirl/app/util/OcrEngineRecognizerReuseTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OcrEngineTest | app/src/test/java/com/scanwhirl/app/util/OcrEngineTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OcrImagePrepTest | app/src/test/java/com/scanwhirl/app/util/OcrImagePrepTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OcrLayoutTest | app/src/test/java/com/scanwhirl/app/util/OcrLayoutTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OcrMergeTest | app/src/test/java/com/scanwhirl/app/util/OcrMergeTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OutputNamesCoPolicyTest | app/src/test/java/com/scanwhirl/app/util/OutputNamesCoPolicyTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.OutputNamesTest | app/src/test/java/com/scanwhirl/app/util/OutputNamesTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.P1FlowSafetyTest | app/src/test/java/com/scanwhirl/app/util/P1FlowSafetyTest.kt | BEHAVIOR | util | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.P1PageRangesTest | app/src/test/java/com/scanwhirl/app/util/P1PageRangesTest.kt | BEHAVIOR | util | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.P1ResizeOutputTest | app/src/test/java/com/scanwhirl/app/util/P1ResizeOutputTest.kt | BEHAVIOR | util | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.P1ShareTest | app/src/test/java/com/scanwhirl/app/util/P1ShareTest.kt | BEHAVIOR | util | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.P1StringsParityTest | app/src/test/java/com/scanwhirl/app/util/P1StringsParityTest.kt | BEHAVIOR | util | P1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.P2ProBillingSignalsTest | app/src/test/java/com/scanwhirl/app/util/P2ProBillingSignalsTest.kt | BEHAVIOR | pro | P2 | — | unit | MERGE→one price-state class | 1 | §4D Pro-price split — merge into one price-state class, keep PRC-001 matrix |
| com.scanwhirl.app.util.PageEditSafetyTest | app/src/test/java/com/scanwhirl/app/util/PageEditSafetyTest.kt | BEHAVIOR | util | M08 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PageNormalizationApi27Test | app/src/test/java/com/scanwhirl/app/util/PageNormalizationApi27Test.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PageNormalizationTest | app/src/test/java/com/scanwhirl/app/util/PageNormalizationTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PageStampPictureTest | app/src/test/java/com/scanwhirl/app/util/PageStampPictureTest.kt | BEHAVIOR | util | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PageStampSuggestTest | app/src/test/java/com/scanwhirl/app/util/PageStampSuggestTest.kt | BEHAVIOR | util | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PageStampTest | app/src/test/java/com/scanwhirl/app/util/PageStampTest.kt | BEHAVIOR | util | L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PageTextMatchesTest | app/src/test/java/com/scanwhirl/app/util/PageTextMatchesTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfAConformanceTest | app/src/test/java/com/scanwhirl/app/util/PdfAConformanceTest.kt | BEHAVIOR | util | H3-1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfAGeneratorTest | app/src/test/java/com/scanwhirl/app/util/PdfAGeneratorTest.kt | BEHAVIOR | util | H3-1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfASamplesTest | app/src/test/java/com/scanwhirl/app/util/PdfASamplesTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfATest | app/src/test/java/com/scanwhirl/app/util/PdfATest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfAesTest | app/src/test/java/com/scanwhirl/app/util/PdfAesTest.kt | BEHAVIOR | util | V5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfDecryptorFailClosedTest | app/src/test/java/com/scanwhirl/app/util/PdfDecryptorFailClosedTest.kt | BEHAVIOR | util | S2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfDecryptorLegacyTest | app/src/test/java/com/scanwhirl/app/util/PdfDecryptorLegacyTest.kt | BEHAVIOR | util | X1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfDecryptorRoundTripTest | app/src/test/java/com/scanwhirl/app/util/PdfDecryptorRoundTripTest.kt | BEHAVIOR | util | S1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfDecryptorTest | app/src/test/java/com/scanwhirl/app/util/PdfDecryptorTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfEncryptorLimitsTest | app/src/test/java/com/scanwhirl/app/util/PdfEncryptorLimitsTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfEncryptorTest | app/src/test/java/com/scanwhirl/app/util/PdfEncryptorTest.kt | BEHAVIOR | util | V5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfGeneratorTest | app/src/test/java/com/scanwhirl/app/util/PdfGeneratorTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfImportBudgetTest | app/src/test/java/com/scanwhirl/app/util/PdfImportBudgetTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfImportFixTest | app/src/test/java/com/scanwhirl/app/util/PdfImportFixTest.kt | REGRESSION | util | I1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfImportRenderTest | app/src/test/java/com/scanwhirl/app/util/PdfImportRenderTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfImportTest | app/src/test/java/com/scanwhirl/app/util/PdfImportTest.kt | BEHAVIOR | util | M07 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfLinkWriterTest | app/src/test/java/com/scanwhirl/app/util/PdfLinkWriterTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfPageGeometryTest | app/src/test/java/com/scanwhirl/app/util/PdfPageGeometryTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfPageRendererReuseTest | app/src/test/java/com/scanwhirl/app/util/PdfPageRendererReuseTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfProtectInteropTest | app/src/test/java/com/scanwhirl/app/util/PdfProtectInteropTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfRobustnessEval | app/src/test/java/com/scanwhirl/app/util/PdfRobustnessEval.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747); eval harness |
| com.scanwhirl.app.util.PdfRobustnessTest | app/src/test/java/com/scanwhirl/app/util/PdfRobustnessTest.kt | BEHAVIOR | util | — | — | owner-flag | KEEP | 1 | owner-flag sentinel: PDFA_EVAL_ON |
| com.scanwhirl.app.util.PdfTextLayerTest | app/src/test/java/com/scanwhirl/app/util/PdfTextLayerTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PdfVerifierTest | app/src/test/java/com/scanwhirl/app/util/PdfVerifierTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PhotoAutoCropFixIdCropTest | app/src/test/java/com/scanwhirl/app/util/PhotoAutoCropFixIdCropTest.kt | REGRESSION | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PhotoAutoCropFrameFitTest | app/src/test/java/com/scanwhirl/app/util/PhotoAutoCropFrameFitTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PlayLicensingKeyTest | app/src/test/java/com/scanwhirl/app/util/PlayLicensingKeyTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PptxWriterTest | app/src/test/java/com/scanwhirl/app/util/PptxWriterTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.PrivacySweepTest | app/src/test/java/com/scanwhirl/app/util/PrivacySweepTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ProBillingAuthenticityTest | app/src/test/java/com/scanwhirl/app/util/ProBillingAuthenticityTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ProBillingConnectSafetyTest | app/src/test/java/com/scanwhirl/app/util/ProBillingConnectSafetyTest.kt | REGRESSION | pro | C2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ProBillingRaceTest | app/src/test/java/com/scanwhirl/app/util/ProBillingRaceTest.kt | BEHAVIOR | pro | R1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ProBillingRecoveryTest | app/src/test/java/com/scanwhirl/app/util/ProBillingRecoveryTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ProBillingTest | app/src/test/java/com/scanwhirl/app/util/ProBillingTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ProGateTest | app/src/test/java/com/scanwhirl/app/util/ProGateTest.kt | BEHAVIOR | pro | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ProtectedShareFallbackTest | app/src/test/java/com/scanwhirl/app/util/ProtectedShareFallbackTest.kt | BEHAVIOR | util | S2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.QuickSortQueueTest | app/src/test/java/com/scanwhirl/app/util/QuickSortQueueTest.kt | BEHAVIOR | util | T4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.R1RedactDefectTest | app/src/test/java/com/scanwhirl/app/util/R1RedactDefectTest.kt | REGRESSION | util | R1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.R1ReviewFixTest | app/src/test/java/com/scanwhirl/app/util/R1ReviewFixTest.kt | REGRESSION | util | R1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ReadingOrderTest | app/src/test/java/com/scanwhirl/app/util/ReadingOrderTest.kt | BEHAVIOR | util | T38 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ResetDialogShadowsRule | app/src/test/java/com/scanwhirl/app/util/ResetDialogShadowsRule.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.util.S1GalleryOrientationTest | app/src/test/java/com/scanwhirl/app/util/S1GalleryOrientationTest.kt | BEHAVIOR | util | S1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.S1StringsTest | app/src/test/java/com/scanwhirl/app/util/S1StringsTest.kt | BEHAVIOR | util | S1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.S2StampSweepTest | app/src/test/java/com/scanwhirl/app/util/S2StampSweepTest.kt | BEHAVIOR | util | S2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SavedSnackbarFixOpenTest | app/src/test/java/com/scanwhirl/app/util/SavedSnackbarFixOpenTest.kt | REGRESSION | util | C1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ScanEnhanceQualityTest | app/src/test/java/com/scanwhirl/app/util/ScanEnhanceQualityTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ScanFilterTest | app/src/test/java/com/scanwhirl/app/util/ScanFilterTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SearchMatcherTest | app/src/test/java/com/scanwhirl/app/util/SearchMatcherTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SearchWordMatchTest | app/src/test/java/com/scanwhirl/app/util/SearchWordMatchTest.kt | BEHAVIOR | util | M08 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SecureViewTest | app/src/test/java/com/scanwhirl/app/util/SecureViewTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SensitiveScanTest | app/src/test/java/com/scanwhirl/app/util/SensitiveScanTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.ShareTestAwait | app/src/test/java/com/scanwhirl/app/util/ShareTestAwait.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747); top-level functions only (no column-0 class) |
| com.scanwhirl.app.util.ShareUtilsTest | app/src/test/java/com/scanwhirl/app/util/ShareUtilsTest.kt | BEHAVIOR | util | G2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SingleFileShareRetentionTest | app/src/test/java/com/scanwhirl/app/util/SingleFileShareRetentionTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.util.SizeUnitsConsistencyTest | app/src/test/java/com/scanwhirl/app/util/SizeUnitsConsistencyTest.kt | BEHAVIOR | util | CP1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SpineLineTest | app/src/test/java/com/scanwhirl/app/util/SpineLineTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.StampKeptOriginalTest | app/src/test/java/com/scanwhirl/app/util/StampKeptOriginalTest.kt | BEHAVIOR | util | H3-3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.StatusLineTest | app/src/test/java/com/scanwhirl/app/util/StatusLineTest.kt | BEHAVIOR | util | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.StringsParityTest | app/src/test/java/com/scanwhirl/app/util/StringsParityTest.kt | BEHAVIOR | util | C2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.SwActivitySession | app/src/test/java/com/scanwhirl/app/util/SwActivitySession.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.util.SwMotionTest | app/src/test/java/com/scanwhirl/app/util/SwMotionTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.T1IdCardJpegDpiTest | app/src/test/java/com/scanwhirl/app/util/T1IdCardJpegDpiTest.kt | BEHAVIOR | util | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.T1PrivacySweepCacheTest | app/src/test/java/com/scanwhirl/app/util/T1PrivacySweepCacheTest.kt | BEHAVIOR | util | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.T1PrivacySweepIndependenceTest | app/src/test/java/com/scanwhirl/app/util/T1PrivacySweepIndependenceTest.kt | BEHAVIOR | util | T1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.TableDetectTest | app/src/test/java/com/scanwhirl/app/util/TableDetectTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.TextHistoryTest | app/src/test/java/com/scanwhirl/app/util/TextHistoryTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.VaultPinHashTest | app/src/test/java/com/scanwhirl/app/util/VaultPinHashTest.kt | BEHAVIOR | vault | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.util.WorkIdle | app/src/test/java/com/scanwhirl/app/util/WorkIdle.kt | SUPPORT | util | — | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.util.XlsxWriterTest | app/src/test/java/com/scanwhirl/app/util/XlsxWriterTest.kt | BEHAVIOR | util | — | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.cb.CbTextSizeTest | app/src/test/java/com/scanwhirl/app/ux130/cb/CbTextSizeTest.kt | PROBE-LEGACY | misc-rounds | ux130-CB (inferred) | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.ux130.fixsh.WallpaperOrderTest | app/src/test/java/com/scanwhirl/app/ux130/fixsh/WallpaperOrderTest.kt | BEHAVIOR | misc-rounds | ux130-FIXSH (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.k.LaneKCardCanvasTest | app/src/test/java/com/scanwhirl/app/ux130/k/LaneKCardCanvasTest.kt | PROBE-LEGACY | misc-rounds | ux130-K | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.ux130.l1.L1ControlBandLayoutTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1ControlBandLayoutTest.kt | PROBE-LEGACY | misc-rounds | ux130-L1 | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.ux130.l1.L1QuickToolsAccessTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1QuickToolsAccessTest.kt | REGRESSION | misc-rounds | ux130-L1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l1.L1RotationStateTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1RotationStateTest.kt | REGRESSION | misc-rounds | ux130-L1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l1.L1ScanCaptionAndNavStateTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1ScanCaptionAndNavStateTest.kt | BEHAVIOR | misc-rounds | ux130-L1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l1.L1SearchSelectionWordingTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1SearchSelectionWordingTest.kt | REGRESSION | misc-rounds | ux130-L1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l1.L1SearchableOutcomeTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1SearchableOutcomeTest.kt | REGRESSION | misc-rounds | ux130-L1 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l1.L1SettingsTargetsAndSizesTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1SettingsTargetsAndSizesTest.kt | PROBE-LEGACY | settings | ux130-L1 (inferred) | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.ux130.l1.L1WallpaperContrastTest | app/src/test/java/com/scanwhirl/app/ux130/l1/L1WallpaperContrastTest.kt | REGRESSION | misc-rounds | ux130-L1 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l2.CropAccessibilityTest | app/src/test/java/com/scanwhirl/app/ux130/l2/CropAccessibilityTest.kt | BEHAVIOR | misc-rounds | ux130-L2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l2.GalleryCropStepTest | app/src/test/java/com/scanwhirl/app/ux130/l2/GalleryCropStepTest.kt | BEHAVIOR | misc-rounds | ux130-L2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l2.ReviewControlsTest | app/src/test/java/com/scanwhirl/app/ux130/l2/ReviewControlsTest.kt | BEHAVIOR | misc-rounds | ux130-L2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l2.ReviewFixTest | app/src/test/java/com/scanwhirl/app/ux130/l2/ReviewFixTest.kt | REGRESSION | misc-rounds | ux130-L2 (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l2.ScannerFallbackResumeTest | app/src/test/java/com/scanwhirl/app/ux130/l2/ScannerFallbackResumeTest.kt | BEHAVIOR | misc-rounds | ux130-L2 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l3.L3Resources | app/src/test/java/com/scanwhirl/app/ux130/l3/L3Resources.kt | SUPPORT | misc-rounds | ux130-L3 | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.ux130.l3.L3_02_IdentityThreadProbeTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_02_IdentityThreadProbeTest.kt | REGRESSION | misc-rounds | ux130-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l3.L3_02_OutputIdentityGuardTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_02_OutputIdentityGuardTest.kt | BEHAVIOR | misc-rounds | ux130-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l3.L3_02_ProducerThreadProbeTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_02_ProducerThreadProbeTest.kt | REGRESSION | misc-rounds | ux130-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l3.L3_02_ResultHierarchyTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_02_ResultHierarchyTest.kt | REGRESSION | misc-rounds | ux130-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l3.L3_03_CompressionPresentationTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_03_CompressionPresentationTest.kt | REGRESSION | misc-rounds | ux130-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l3.L3_03_StackedLabelTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_03_StackedLabelTest.kt | PROBE-LEGACY | misc-rounds | ux130-L3 | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.ux130.l3.L3_04_BatchChipWrapTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_04_BatchChipWrapTest.kt | PROBE-LEGACY | misc-rounds | ux130-L3 | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.ux130.l3.L3_04_MergeBatchAccessibilityTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_04_MergeBatchAccessibilityTest.kt | REGRESSION | misc-rounds | ux130-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l3.L3_05_LocalizedFailuresTest | app/src/test/java/com/scanwhirl/app/ux130/l3/L3_05_LocalizedFailuresTest.kt | REGRESSION | misc-rounds | ux130-L3 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l4.L4PdfStampTest | app/src/test/java/com/scanwhirl/app/ux130/l4/L4PdfStampTest.kt | BEHAVIOR | misc-rounds | ux130-L4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l4.L4StringsTest | app/src/test/java/com/scanwhirl/app/ux130/l4/L4StringsTest.kt | BEHAVIOR | misc-rounds | ux130-L4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l4.L4ViewerEditorTest | app/src/test/java/com/scanwhirl/app/ux130/l4/L4ViewerEditorTest.kt | BEHAVIOR | misc-rounds | ux130-L4 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l5.L5BackupStatusTest | app/src/test/java/com/scanwhirl/app/ux130/l5/L5BackupStatusTest.kt | BEHAVIOR | backup | ux130-L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l5.L5KitFoundationTest | app/src/test/java/com/scanwhirl/app/ux130/l5/L5KitFoundationTest.kt | BEHAVIOR | misc-rounds | ux130-L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l5.L5ProScreenTest | app/src/test/java/com/scanwhirl/app/ux130/l5/L5ProScreenTest.kt | BEHAVIOR | pro | ux130-L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.l5.L5VaultTrustTest | app/src/test/java/com/scanwhirl/app/ux130/l5/L5VaultTrustTest.kt | BEHAVIOR | vault | ux130-L5 | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.sb.ScanDiscWinnerTest | app/src/test/java/com/scanwhirl/app/ux130/sb/ScanDiscWinnerTest.kt | BEHAVIOR | misc-rounds | ux130-SB (inferred) | — | unit | KEEP | 1 | mixed class — secondary geometry tags (§2.2 caution) |
| com.scanwhirl.app.ux130.uxg.UxgG2RotationTest | app/src/test/java/com/scanwhirl/app/ux130/uxg/UxgG2RotationTest.kt | BEHAVIOR | misc-rounds | ux130-UXG | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.uxg.UxgResourceSemanticsTest | app/src/test/java/com/scanwhirl/app/ux130/uxg/UxgResourceSemanticsTest.kt | BEHAVIOR | misc-rounds | ux130-UXG | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.uxg.UxgSourceTest | app/src/test/java/com/scanwhirl/app/ux130/uxg/UxgSourceTest.kt | BEHAVIOR | misc-rounds | ux130-UXG | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2l.V2DeviceReflowTest | app/src/test/java/com/scanwhirl/app/ux130/v2l/V2DeviceReflowTest.kt | BEHAVIOR | misc-rounds | ux130-V2L | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2l.V2OrganizeRouteTest | app/src/test/java/com/scanwhirl/app/ux130/v2l/V2OrganizeRouteTest.kt | REGRESSION | misc-rounds | ux130-V2L | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2l.V2PerfTest | app/src/test/java/com/scanwhirl/app/ux130/v2l/V2PerfTest.kt | REGRESSION | misc-rounds | ux130-V2L | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2l.V2TrashPluralTest | app/src/test/java/com/scanwhirl/app/ux130/v2l/V2TrashPluralTest.kt | BEHAVIOR | misc-rounds | ux130-V2L | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2r.R1BackupInterruptionTest | app/src/test/java/com/scanwhirl/app/ux130/v2r/R1BackupInterruptionTest.kt | BEHAVIOR | backup | ux130-V2R | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2r.R1TypeAndRoleAuditTest | app/src/test/java/com/scanwhirl/app/ux130/v2r/R1TypeAndRoleAuditTest.kt | PROBE-LEGACY | misc-rounds | ux130-V2R | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.ux130.v2r.R2ThemeTokenTest | app/src/test/java/com/scanwhirl/app/ux130/v2r/R2ThemeTokenTest.kt | BEHAVIOR | misc-rounds | ux130-V2R | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2r.V2RMoveBackSafetyTest | app/src/test/java/com/scanwhirl/app/ux130/v2r/V2RMoveBackSafetyTest.kt | REGRESSION | misc-rounds | ux130-V2R | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.ux130.v2r.V2RProToolsExpansionTest | app/src/test/java/com/scanwhirl/app/ux130/v2r/V2RProToolsExpansionTest.kt | BEHAVIOR | pro | ux130-V2R (inferred) | — | unit | MERGE→ProToolsExpandTest | 1 | §4D orphan/dupe — merge, keep every named scenario |
| com.scanwhirl.app.ux130.v2r.V2RVaultMoveBackTest | app/src/test/java/com/scanwhirl/app/ux130/v2r/V2RVaultMoveBackTest.kt | BEHAVIOR | vault | ux130-V2R | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2c.C1CropPrecisionTest | app/src/test/java/com/scanwhirl/app/v2c/C1CropPrecisionTest.kt | BEHAVIOR | misc-rounds | V2C | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2c.C2ReviewReceiptsTest | app/src/test/java/com/scanwhirl/app/v2c/C2ReviewReceiptsTest.kt | BEHAVIOR | misc-rounds | V2C | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2c.V2cCleanupTest | app/src/test/java/com/scanwhirl/app/v2c/V2cCleanupTest.kt | BEHAVIOR | misc-rounds | V2C (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2t.V2tResources | app/src/test/java/com/scanwhirl/app/v2t/V2tResources.kt | SUPPORT | misc-rounds | V2T (inferred) | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.v2t.V2t_T1_DurableReceiptTest | app/src/test/java/com/scanwhirl/app/v2t/V2t_T1_DurableReceiptTest.kt | REGRESSION | misc-rounds | V2T (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2t.V2t_T2_ChainIdentityTest | app/src/test/java/com/scanwhirl/app/v2t/V2t_T2_ChainIdentityTest.kt | BEHAVIOR | misc-rounds | V2T | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2t.V2t_T2_QuickTargetsTest | app/src/test/java/com/scanwhirl/app/v2t/V2t_T2_QuickTargetsTest.kt | PROBE-LEGACY | misc-rounds | V2T (inferred) | — | unit | MERGE→screen visual-gates | 1 | §4C round-package geometry probe — merge exact-dp asserts into current screen visual-gates |
| com.scanwhirl.app.v2v.V1LocalizedErrorsTest | app/src/test/java/com/scanwhirl/app/v2v/V1LocalizedErrorsTest.kt | BEHAVIOR | misc-rounds | V2V | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2v.V2ReceiptAndSignatureTest | app/src/test/java/com/scanwhirl/app/v2v/V2ReceiptAndSignatureTest.kt | BEHAVIOR | misc-rounds | V2V | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2v.V2vActionsSheetRowsTest | app/src/test/java/com/scanwhirl/app/v2v/V2vActionsSheetRowsTest.kt | BEHAVIOR | misc-rounds | V2V (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2v.V2vFindEmptyTest | app/src/test/java/com/scanwhirl/app/v2v/V2vFindEmptyTest.kt | BEHAVIOR | misc-rounds | V2V (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.v2v.V2vProtectedHonestyTest | app/src/test/java/com/scanwhirl/app/v2v/V2vProtectedHonestyTest.kt | BEHAVIOR | misc-rounds | V2V (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.w5e.VaultSetupRenderTest | app/src/test/java/com/scanwhirl/app/w5e/VaultSetupRenderTest.kt | PROBE-LEGACY | vault | W5E (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified; FLAG_SECURE screen — atlas cannot capture it; keep rendered evidence (§4B/§7.4) |
| com.scanwhirl.app.w5e.W5eHonestyTest | app/src/test/java/com/scanwhirl/app/w5e/W5eHonestyTest.kt | BEHAVIOR | misc-rounds | W5E (inferred) | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.w5e.W5eToolRenderTest | app/src/test/java/com/scanwhirl/app/w5e/W5eToolRenderTest.kt | PROBE-LEGACY | misc-rounds | W5E (inferred) | — | unit | MERGE→RenderMatrix fleet | 1 | §4B evidence render — re-express as RenderMatrix.render(...); retire only after PNGs verified |
| com.scanwhirl.app.wc.VisibleWords | app/src/test/java/com/scanwhirl/app/wc/VisibleWords.kt | SUPPORT | misc-rounds | WC | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.wc.WcHarness | app/src/test/java/com/scanwhirl/app/wc/WcHarness.kt | SUPPORT | misc-rounds | WC | — | unit | KEEP | 1 | zero-test support/harness file (not in 747) |
| com.scanwhirl.app.wc.WordBudgetGateTest | app/src/test/java/com/scanwhirl/app/wc/WordBudgetGateTest.kt | BEHAVIOR | misc-rounds | WC | — | unit | KEEP | 1 |  |
| com.scanwhirl.app.wc.WordBudgetReportTest | app/src/test/java/com/scanwhirl/app/wc/WordBudgetReportTest.kt | PROBE-LEGACY | misc-rounds | WC | — | unit | DROP-CANDIDATE→tools | 1 | §4A eval/report probe — move to tools/owner-QA scripts; flag-gated/no-op in CI so gate coverage is unchanged |
