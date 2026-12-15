package com.aniket.melodify.app.data.audiobook.engine;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;

/** Align phone groups to words without inventing context when the counts disagree. */
final class MithiEdgePhoneGroups {
    private MithiEdgePhoneGroups() {}
    static int[] owners(long[] phones,long space,Set<Long> punctuation,int expectedWords) throws IOException {
        if(phones.length<3 || phones.length>1024 || expectedWords<1) throw new IOException("Invalid Mithi phone group input");
        int[] owner=new int[phones.length];
        Arrays.fill(owner,-1);
        int word=-1;
        boolean inWord=false;
        for(int i=1;i<phones.length-1;i++){
            long phone=phones[i];
            if(phone==space){inWord=false;continue;}
            if(!punctuation.contains(phone) && !inWord){word++;inWord=true;}
            owner[i]=word;
        }
        if(word+1!=expectedWords)throw new IOException("Phone groups do not match the normalized words");
        return owner;
    }
}
