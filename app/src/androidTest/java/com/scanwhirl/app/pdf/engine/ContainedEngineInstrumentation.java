package com.scanwhirl.app.pdf.engine;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import com.scanwhirl.app.util.pdfengine.DigitalPdfHandle;
import com.scanwhirl.app.pdf.engine.PdfEngineError;
import com.scanwhirl.app.util.pdfengine.PdfInspection;
import com.scanwhirl.app.util.pdfengine.PdfTextPage;
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;

import java.io.File;
import java.util.List;

/**
 * Minified-release smoke for the contained engine process. Runs one real remote workflow
 * (inspect/open/extract/copy), times the first bind, then forces the service process to
 * kill itself and requires a typed Crashed refusal followed by a successful rebind.
 * Only built when -PpdfEngineTestHooks is set; the service hook is disabled otherwise.
 */
public final class ContainedEngineInstrumentation extends Instrumentation {

    private static final String TAG = "ContainedEngineSmoke";

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        RemoteDigitalPdfEngine engine = null;
        try {
            Context context = getTargetContext();
            PDFBoxResourceLoader.init(context);
            File source = new File(context.getCacheDir(), "contained-smoke.pdf");
            createPdf(source);

            engine = RemoteDigitalPdfEngine.create(context);
            long started = System.nanoTime();
            PdfInspection inspection = engine.inspect(source, null);
            long coldMs = (System.nanoTime() - started) / 1_000_000L;
            if (inspection.getPageCount() != 1 || !inspection.getHasText()) {
                throw new AssertionError("remote inspection lost the page or its text");
            }

            DigitalPdfHandle handle = engine.open(source, null);
            List<PdfTextPage> text = engine.extractText(handle, null);
            if (text.size() != 1 || !text.get(0).getText().contains("CONTAINED-ENGINE")) {
                throw new AssertionError("remote extraction lost the text");
            }
            File copy = new File(context.getCacheDir(), "contained-smoke-copy.pdf");
            DigitalPdfHandle copied = engine.copyPages(handle, new int[]{0}, copy);
            if (copied.getPageCount() != 1) {
                throw new AssertionError("remote copy lost the page");
            }
            copied.close();
            handle.close();

            if (!com.scanwhirl.app.BuildConfig.PDF_ENGINE_TEST_HOOKS) {
                throw new AssertionError("PDF_ENGINE_TEST_HOOKS is false in the smoke build");
            }
            int beforePid = engine.servicePidForTests();
            engine.forceServiceDeathForTests();
            boolean crashed = false;
            try {
                engine.open(source, null);
            } catch (PdfEngineError.Crashed expected) {
                crashed = true;
                Log.i(TAG, "observed binder death mapped to Crashed");
            }
            if (!crashed) {
                throw new AssertionError("the forced kill did not produce a transport Crashed");
            }
            int afterPid = engine.servicePidForTests();
            if (beforePid == afterPid) {
                throw new AssertionError("the service PID did not change after the real kill");
            }

            try {
                engine.testTimeoutForTests();
                throw new AssertionError("the forced hang did not time out");
            } catch (PdfEngineError.LimitExceeded expected) {
                Log.i(TAG, "real client timeout mapped to LimitExceeded");
            }

            DigitalPdfHandle rebound = engine.open(source, null);
            rebound.close();

            Log.i(TAG, "contained engine workflow OK cold_bind_ms=" + coldMs
                + " pid_before=" + beforePid + " pid_after=" + afterPid);
            result.putString("result", "contained engine workflow OK cold_bind_ms=" + coldMs
                + " pid_before=" + beforePid + " pid_after=" + afterPid);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            Log.e(TAG, "contained engine workflow FAILED", failure);
            java.io.StringWriter writer = new java.io.StringWriter();
            failure.printStackTrace(new java.io.PrintWriter(writer));
            result.putString("result", "contained engine workflow FAILED: " + writer.toString());
            finish(Activity.RESULT_CANCELED, result);
        } finally {
            if (engine != null) {
                try {
                    engine.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
        }
    }

    private static void createPdf(File file) throws Exception {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDPageContentStream stream = new PDPageContentStream(document, page);
            try {
                stream.beginText();
                stream.setFont(PDType1Font.HELVETICA_BOLD, 14f);
                stream.newLineAtOffset(50f, 700f);
                stream.showText("CONTAINED-ENGINE page 1");
                stream.endText();
            } finally {
                stream.close();
            }
            document.save(file);
        } finally {
            document.close();
        }
    }
}
