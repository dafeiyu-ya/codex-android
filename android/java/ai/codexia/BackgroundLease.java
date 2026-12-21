package ai.codexia;

/** Main-thread policy. An install borrows foreground priority, never the user's switch. */
final class BackgroundLease {
    record Work(int running,int queued,int terminals,boolean waiting,boolean installing,boolean writing){
        static final Work NONE=new Work(0,0,0,false,false,false);
        boolean busy(){return running>0||queued>0||terminals>0||waiting||installing||writing;}
    }
    private boolean manual,removed;
    private int installs;
    private long revision,manualId;
    boolean wanted(){return manual||installs>0;}
    boolean manual(){return manual;}
    boolean installing(){return installs>0;}
    boolean removed(){return removed&&manual;}
    long manualId(){return manualId;}
    void manual(boolean on){
        if(on==manual)return;
        manual=on;removed=false;manualId++;revision++;
    }
    void install(boolean on){installs=on?installs+1:Math.max(0,installs-1);revision++;}
    void returned(){removed=false;revision++;}
    void swiped(){if(manual){removed=true;revision++;}}
    void denied(){manual(false);installs=0;revision++;}
    long probe(){return removed()&&!installing()?++revision:0;}
    boolean releaseIdle(long ticket,Work work){
        if(ticket<=0||ticket!=revision||!removed()||installing()||work.busy())return false;
        manual(false);return true;
    }
}
