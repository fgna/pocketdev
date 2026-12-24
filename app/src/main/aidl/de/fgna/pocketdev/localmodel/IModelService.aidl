package de.fgna.pocketdev.localmodel;

import android.os.ParcelFileDescriptor;
import de.fgna.pocketdev.localmodel.IModelCallback;

/** Every load and ask is answered by exactly one loaded, finished or failed. */
oneway interface IModelService {
    void load(in ParcelFileDescriptor file, String library, int contextSize, int threads, IModelCallback callback);
    void ask(String question);
    void cancel();
}
