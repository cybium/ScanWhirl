package com.scanwhirl.app.pdf.engine;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;

import com.scanwhirl.app.util.pdfengine.DigitalPdfHandle;
import com.scanwhirl.app.pdf.engine.PdfEngineError;
import com.scanwhirl.app.util.pdfengine.PdfInspection;
import com.scanwhirl.app.util.pdfengine.PdfRenderedPage;
import com.scanwhirl.app.util.pdfengine.PdfTextCursor;
import com.scanwhirl.app.util.pdfengine.PdfTextPage;
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Minified-release smoke for the contained engine process. Runs one real remote workflow
 * (inspect/open/extract/copy), times the first bind, then forces the service process to
 * kill itself and requires a typed Crashed refusal followed by a successful rebind.
 * Only built when -PpdfEngineTestHooks is set; the service hook is disabled otherwise.
 */
public final class ContainedEngineInstrumentation extends Instrumentation {

    private static final String TAG = "ContainedEngineSmoke";
    // Fictional classic-xref PDF, and an independently encrypted RC4-128 copy with
    // signed /P=-3904 (no extraction, modification or print). No parser in main.
    private static final String PLAIN =
          "JVBERi0xLjQKMSAwIG9iago8PCAvVHlwZSAvQ2F0YWxvZyAvUGFnZXMgMiAwIFIgPj4KZW5kb2JqCjIgMCBvYmoKPDwgL1R5cGUg"
        + "L1BhZ2VzIC9Db3VudCAxIC9LaWRzIFszIDAgUl0gPj4KZW5kb2JqCjMgMCBvYmoKPDwgL1R5cGUgL1BhZ2UgL1BhcmVudCAyIDAg"
        + "UiAvTWVkaWFCb3ggWzAgMCA1OTUgODQyXSAvUmVzb3VyY2VzIDw8IC9Gb250IDw8IC9GMSA0IDAgUiA+PiA+PiAvQ29udGVudHMg"
        + "NSAwIFIgPj4KZW5kb2JqCjQgMCBvYmoKPDwgL1R5cGUgL0ZvbnQgL1N1YnR5cGUgL1R5cGUxIC9CYXNlRm9udCAvSGVsdmV0aWNh"
        + "LUJvbGQgPj4KZW5kb2JqCjUgMCBvYmoKPDwgL0xlbmd0aCA1NSA+PgpzdHJlYW0KQlQgL0YxIDE0IFRmIDUwIDcwMCBUZCAoQ09O"
        + "VEFJTkVELUVOR0lORSBwYWdlIDEpIFRqIEVUCmVuZHN0cmVhbQplbmRvYmoKeHJlZgowIDYKMDAwMDAwMDAwMCA2NTUzNSBmIAow"
        + "MDAwMDAwMDA5IDAwMDAwIG4gCjAwMDAwMDAwNTggMDAwMDAgbiAKMDAwMDAwMDExNSAwMDAwMCBuIAowMDAwMDAwMjQxIDAwMDAw"
        + "IG4gCjAwMDAwMDAzMTYgMDAwMDAgbiAKdHJhaWxlcgo8PCAvU2l6ZSA2IC9Sb290IDEgMCBSID4+CnN0YXJ0eHJlZgo0MjAKJSVF"
        + "T0YK";
    private static final String RESTRICTED =
          "JVBERi0xLjMKJeLjz9MKMSAwIG9iago8PAovVHlwZSAvQ2F0YWxvZwovUGFnZXMgMiAwIFIKPj4KZW5kb2JqCjIgMCBvYmoKPDwK"
        + "L1R5cGUgL1BhZ2VzCi9Db3VudCAxCi9LaWRzIFsgMyAwIFIgXQo+PgplbmRvYmoKMyAwIG9iago8PAovVHlwZSAvUGFnZQovUGFy"
        + "ZW50IDIgMCBSCi9NZWRpYUJveCBbIDAgMCA1OTUgODQyIF0KL1Jlc291cmNlcyA8PAovRm9udCA8PAovRjEgNCAwIFIKPj4KPj4K"
        + "L0NvbnRlbnRzIDUgMCBSCj4+CmVuZG9iago0IDAgb2JqCjw8Ci9UeXBlIC9Gb250Ci9TdWJ0eXBlIC9UeXBlMQovQmFzZUZvbnQg"
        + "L0hlbHZldGljYS1Cb2xkCj4+CmVuZG9iago1IDAgb2JqCjw8Ci9MZW5ndGggNTUKPj4Kc3RyZWFtCkgB3uOFNqkwaj0uMDO/yKtR"
        + "nigxqN20k4BHqq0KKdiBvks/ULAnNOd2LgY++MBi/ESP2kLv2+YKZW5kc3RyZWFtCmVuZG9iago2IDAgb2JqCjw8Ci9WIDIKL1Ig"
        + "MwovTGVuZ3RoIDEyOAovUCAtMzkwNAovRmlsdGVyIC9TdGFuZGFyZAovTyA8MGJhMzgzNWY4OGY5MDM4OGU3NGU1NDU4NDEyNWNl"
        + "MTQyYmUwZGUyNGM2YjBkMzc3NDZlMDc1Yjg5MTc1NjY3MT4KL1UgPDA2OGRiYmQ2ZjQ3Yzg2YmNlYjE4NGRjZDMxNDFjNzY5Mjhi"
        + "ZjRlNWU0ZTc1OGE0MTY0MDA0ZTU2ZmZmYTAxMDg+Cj4+CmVuZG9iagp4cmVmCjAgNwowMDAwMDAwMDAwIDY1NTM1IGYgCjAwMDAw"
        + "MDAwMTUgMDAwMDAgbiAKMDAwMDAwMDA2NCAwMDAwMCBuIAowMDAwMDAwMTIzIDAwMDAwIG4gCjAwMDAwMDAyNTEgMDAwMDAgbiAK"
        + "MDAwMDAwMDMyNiAwMDAwMCBuIAowMDAwMDAwNDMxIDAwMDAwIG4gCnRyYWlsZXIKPDwKL1NpemUgNwovUm9vdCAxIDAgUgovSUQg"
        + "WyA8ZGYzODMxNjRiOTFhOGUxNDJiZmM2ZWE0ZTkyMTljYmQ+IDxkZjM4MzE2NGI5MWE4ZTE0MmJmYzZlYTRlOTIxOWNiZD4gXQov"
        + "RW5jcnlwdCA2IDAgUgo+PgpzdGFydHhyZWYKNjQxCiUlRU9GCg==";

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
            File source = new File(context.getCacheDir(), "contained-smoke.pdf");
            writeFixture(source, PLAIN);

            engine = RemoteDigitalPdfEngine.create(context);
            long started = System.nanoTime();
            PdfInspection inspection = engine.inspect(source, null);
            long coldMs = (System.nanoTime() - started) / 1_000_000L;
            if (inspection.getPageCount() != 1 || !inspection.getHasText()) {
                throw new AssertionError("remote inspection lost the page or its text");
            }

            DigitalPdfHandle handle = engine.open(source, null);
            assertText(engine, handle);
            File copy = new File(context.getCacheDir(), "contained-smoke-copy.pdf");
            DigitalPdfHandle copied = engine.copyPages(handle, new int[]{0}, copy);
            if (copied.getPageCount() != 1) {
                throw new AssertionError("remote copy lost the page");
            }
            copied.close();
            handle.close();
            verifyRestrictedWorkflow(context, engine);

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

    private static void assertText(RemoteDigitalPdfEngine engine, DigitalPdfHandle handle) throws Exception {
        try (PdfTextCursor cursor = engine.extractText(handle, null)) {
            PdfTextPage page = cursor.next();
            if (cursor.getPageCount() != 1 || page == null ||
                !page.getText().contains("CONTAINED-ENGINE") || cursor.next() != null) {
                throw new AssertionError("remote extraction lost the text");
            }
        }
    }

    private static void verifyRestrictedWorkflow(Context context, RemoteDigitalPdfEngine engine) throws Exception {
        File source = new File(context.getCacheDir(), "contained-smoke-restricted.pdf");
        File destination = new File(context.getCacheDir(), "contained-smoke-authorized.pdf");
        writeFixture(source, RESTRICTED);
        PdfInspection inspection = engine.inspect(source, "user");
        if (!inspection.getSourceWasEncrypted() || inspection.getPermissions().getOwner() ||
            inspection.getPermissions().getCanExtract() || inspection.getPermissions().getCanModify() ||
            inspection.getPermissions().getCanPrint()) {
            throw new AssertionError("restricted inspection lost the authenticated user permissions");
        }
        // The production Messenger decoder validates the actual reply's exact key set
        // and rejects file descriptors. These open/edit calls must pass that check.
        try (DigitalPdfHandle user = engine.open(source, "user")) {
            if (!source.equals(user.getFile()) || !user.getSourceWasEncrypted() ||
                user.getPermissions().getOwner() || user.getPermissions().getCanExtract() ||
                user.getPermissions().getCanModify() || user.getPermissions().getCanPrint() ||
                !user.getDigest().isEmpty()) {
                throw new AssertionError("the user handle exposed working bytes or lost restrictions");
            }
            expectUnsupported(() -> engine.extractText(user, null).close());
            expectUnsupported(() -> engine.renderPage(user, 0, 128, 128).close());
            expectUnsupported(() -> engine.beginEdit(user).close());
            expectUnsupported(() -> engine.copyPages(user, new int[]{0}, destination).close());
            expectUnsupported(() -> engine.saveFull(user, destination).close());
            if (destination.exists()) throw new AssertionError("restricted operation published a PDF");
        }
        try (DigitalPdfHandle owner = engine.open(source, "owner");
             DigitalPdfHandle edit = engine.beginEdit(owner)) {
            if (!source.equals(owner.getFile()) || !owner.getSourceWasEncrypted() ||
                !owner.getPermissions().getOwner() || !owner.getDigest().isEmpty() ||
                edit.getFile() != null || !edit.getDigest().isEmpty() ||
                !edit.getSourceWasEncrypted() || !edit.getPermissions().getOwner()) {
                throw new AssertionError("owner open/edit returned a working path or lost the grant");
            }
            if (destination.exists()) throw new AssertionError("beginEdit published plaintext");
            assertText(engine, owner);
            try (PdfRenderedPage rendered = engine.renderPage(owner, 0, 128, 128)) {
                if (rendered.getBitmap().getWidth() <= 0) throw new AssertionError("owner render failed");
            }
            try (DigitalPdfHandle output = engine.saveFull(edit, destination)) {
                if (!destination.equals(output.getFile()) || output.getSourceWasEncrypted()) {
                    throw new AssertionError("verified save did not return the published output");
                }
                assertText(engine, output);
            }
        }
        Log.i(TAG, "restricted user denied; owner verified; Binder open/edit replies pathless and descriptor-free");
    }

    private interface CheckedAction {
        void run() throws Exception;
    }

    private static void expectUnsupported(CheckedAction action) throws Exception {
        try {
            action.run();
            throw new AssertionError("a user-password restriction was ignored");
        } catch (PdfEngineError.UnsupportedFeature expected) {
            // Typed refusal from the real service.
        }
    }

    private static void writeFixture(File file, String base64) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(Base64.decode(base64, Base64.DEFAULT));
        }
    }
}
