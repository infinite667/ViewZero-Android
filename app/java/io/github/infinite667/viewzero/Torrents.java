package io.github.infinite667.viewzero;

/** The torrent engine, which is a Rust library of its own. Only the process of Downloader loads it. */
final class Torrents {
    static { System.loadLibrary("viewzero_torrent"); }
    /** Null when it runs, otherwise why it does not. */
    static native String begin(String folder);
    /** Either a link or the bytes of a torrent file. An empty folder makes a new one, any other goes on with the files in it. */
    static native void add(long key, String link, byte[] file, String folder);
    static native void pause(long key, boolean on);
    static native void remove(long key, boolean files);
    static native String report();
    /** The files inside the folder of the torrent, one on each line. */
    static native String files(long key);
    static native byte[] bytes(long key);
    static native void end();
}
