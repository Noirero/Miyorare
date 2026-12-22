package org.koitharu.kotatsu.local.data.input;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

interface IOreoPdfDocument {
    int openDocument(in ParcelFileDescriptor input);
    @nullable Bitmap renderPage(int index, int maxEdge);
    boolean closeDocument();
    oneway void retire();
}
