package de.fgna.pocketdev.localmodel;

oneway interface IModelCallback {
    void loaded(String description);
    void text(String part);
    void finished();
    void failed(String message);
}
