package kr.lumi.player;

import java.io.IOException;
import java.io.OutputStream;

/** A never-published destination is always removed, even when opening or closing the stream fails. */
final class SceneStore {
    interface Destination {
        OutputStream open() throws IOException;
        void publish() throws IOException;
        void discard();
    }
    interface Encoder { boolean encode(OutputStream stream) throws IOException; }

    static void save(Destination target,Encoder encoder) throws IOException {
        boolean saved=false;
        try {
            try(OutputStream out=target.open()) {
                if(out==null || !encoder.encode(out))throw new IOException("Image encoding failed");
                out.flush();
            }
            target.publish();
            saved=true;
        } finally {
            if(!saved)target.discard();
        }
    }
}
