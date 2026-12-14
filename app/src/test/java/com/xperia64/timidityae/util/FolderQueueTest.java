package com.xperia64.timidityae.util;

import org.junit.Test;
import java.util.Arrays;
import java.util.ArrayList;
import static org.junit.Assert.*;

public class FolderQueueTest {
    @Test public void nestedFoldersInOrderWithCycle() throws Exception {
        assertEquals(Arrays.asList("root","a","deep","b"), FolderQueue.collect("root",(id,q,dirs)->{
            q.add(id);
            if(id.equals("root")) dirs.addAll(Arrays.asList("a","b"));
            if(id.equals("a")) dirs.add("deep");
            if(id.equals("deep")) dirs.add("root");
        },()->false,n->{}));
    }

    @Test public void notCappedBySearch() throws Exception {
        ArrayList<String> songs=FolderQueue.collect("0",(id,q,dirs)->{
            int level=Integer.parseInt(id);
            if(level<25) dirs.add(String.valueOf(level+1));
            for(int i=0;i<40;i++) q.add(id+"/"+i);
        },()->false,n->{});
        assertEquals(1040,songs.size());
        assertEquals("25/39",songs.get(1039));
    }

    @Test public void cancellationDiscardsPartialList() throws Exception {
        boolean[] stop={false};
        assertNull(FolderQueue.collect("root",(id,q,dirs)->{
            q.add("song"); dirs.add("child"); stop[0]=true;
        },()->stop[0],n->fail()));
    }

    @Test public void emptyDirectory() throws Exception {
        assertTrue(FolderQueue.collect("root",(id,q,dirs)->{},()->false,n->{}).isEmpty());
    }
}
