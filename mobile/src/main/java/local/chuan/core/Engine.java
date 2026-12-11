package local.chuan.core;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static local.chuan.core.Protocol.*;

/** Chuan protocol 1 host. No Android dependencies: exercised against the Windows host on the JVM. */
public final class Engine implements Closeable {
    public static final String VERSION="2.6.1";
    static final long BROWSER_PRESENCE_GRACE=5*60*1000L;
    public static final class Config {
        public volatile String id=random(),name="Android 手机";
        public volatile int port=45871,discoveryPort=45872;
        public volatile boolean autoReceive=true,shareSoftware=true,zipFolders=false;
        public volatile long maxFiles,maxBytes;
        public File receiveDirectory,relayDirectory;
        public Config(File directory){receiveDirectory=directory;relayDirectory=new File(directory.getParentFile(),"relay");}
    }
    public interface Platform {
        InputStream asset(String name)throws IOException;
        File apk();
        String saved(Job job)throws IOException;
        void deleted(Job job)throws IOException;
        void settingsChanged(Config config);
        default boolean externalStorage(){return false;}
        default Map<String,Object> diagnosticResources(){return Json.map();}
        default String existing(String path,boolean directory,long size,String digest,Check check)throws IOException{return null;}
        default Source publishedSource(Job job,String publicUri,String name){return null;}
    }
    public interface Check {void run()throws IOException;}
    public interface Opener {InputStream open()throws IOException;}
    public static final class Source {
        public String fingerprint="";
        public final String path;public final long size;public final Opener opener;public boolean directory;
        public Source(String path,long size,Opener opener){this.path=safePath(path);if(size<0)throw new IllegalArgumentException("文件长度未知");this.size=size;this.opener=opener;}
        public static Source directory(String path){Source source=new Source(path,0,()->new ByteArrayInputStream(new byte[0]));source.directory=true;return source;}
        public static Source file(File file,String path){return new Source(path,file.length(),()->new FileInputStream(file));}
    }
    public static final class Peer {
        public String id,name,ip,owner="",gateway="",instance="",platform="";public int port;public long seen;public boolean browser,directoryReceive,reachable=true;
        public Peer(String id,String name,String ip,int port){this.id=id;this.name=name;this.ip=ip;this.port=port;seen=now();}
        Peer copy(){Peer peer=new Peer(id,name,ip,port);peer.owner=owner;peer.gateway=gateway;peer.instance=instance;peer.platform=platform;peer.browser=browser;peer.directoryReceive=directoryReceive;peer.seen=seen;peer.reachable=reachable;return peer;}
    }
    public static final class Job {
        public volatile boolean paused,remotePaused;public boolean resumeReset;
        public final long id;public String name,peer,error="",activity="",resumeActivity="",webTab="",nativeOwner="",folderId="",folderName="",batchId="",owner="",recipient="",target="",upload="",displaySender="",publicUri="",stage="",storageKey="",asyncOfferKey="";
        public long total,done,folderTotal,folderCount,started=now(),finished;
        public int state,item;public double speed;public boolean directory,skipped,folderStopped;public boolean receiving,requestOnly,awaitingApproval,staging,nativeHidden,removed;
        public volatile long retryDeadline;public volatile boolean retryExpired;public volatile boolean cancelled;public boolean retryPending,announced,offerApproved,browserPaused,verificationPending;public String selection;public List<Item> offerItems=Collections.emptyList();
        public File file;public Source source;public ZipStore.Plan archivePlan;public List<Source> archiveSources=Collections.emptyList();final Set<Socket> sockets=ConcurrentHashMap.newKeySet();final Set<String> hiddenClients=new HashSet<>();
        boolean direct,directParallel,directOutgoing;
        String directOrigin="",directSenderIp="",directSenderId="",directSenderInstance="",directToken="";
        int directSenderPort;long directRemoteId;
        String directGatewayIp="",directGatewayId="",directAllowedOrigin="";
        int directGatewayPort;long directProxyId;volatile long lastDirectPushMs;long directOfflineAt;
        final java.util.concurrent.atomic.AtomicBoolean directPushInFlight=new java.util.concurrent.atomic.AtomicBoolean(),directPushDirty=new java.util.concurrent.atomic.AtomicBoolean();
        String directUploadBase="",directUploadToken="",directUploadServer="",directUploadInstance="";
        long progressAt=now(),progressBytes,traceAt,traceCreated,traceSample,traceBytes;int traceState=-1;String tracePhase="",traceError="";
        Job(long id,String name,String peer,long total,boolean receiving){this.id=id;this.name=name;this.peer=peer;this.total=total;this.receiving=receiving;}
    }
    public static final class Item {public String name;public boolean folder;public long count,total;Item(String name,boolean folder,long count,long total){this.name=name;this.folder=folder;this.count=count;this.total=total;}}
    static final class Session {
        boolean directoryReceive;String client,id,name="",deviceModel="",userAgent="",origin="",hostIp="",token=random(),ip,platform="web";long ping,pingAt,ack,maxFiles,maxBytes,lastSeen=now();final Map<String,Long> tabs=new HashMap<>();final Set<String> openTabs=new HashSet<>();final Map<String,String> notes=new HashMap<>();
    }
    static final class Batch {
        String key,id,owner,target,recipient,selection="",directUploadToken="",directOrigin="",gwIp="";boolean announced;final Set<Integer> cancelledItems=new HashSet<>(),announcedItems=new HashSet<>();List<Item> items;long touched=now();long[] counts,bytes;final Set<String> paths=new HashSet<>();final Map<Integer,File> roots=new HashMap<>();
    }
    final Object lock=new Object();public final Config config;public final String instance=random();final Platform platform;
    final Map<String,Peer> peers=new LinkedHashMap<>();final Map<Long,Job> jobs=new LinkedHashMap<>();final Map<String,Session> sessions=new LinkedHashMap<>();final Map<String,Batch> batches=new LinkedHashMap<>();
    final Map<String,String> hostNames=new ConcurrentHashMap<>();final Map<String,String> notes=new HashMap<>();long ping,pingAt;
    final AtomicLong nextJob=new AtomicLong(1);final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
    final ExecutorService approvals=new ThreadPoolExecutor(0,12,30,TimeUnit.SECONDS,new SynchronousQueue<Runnable>());
    final ScheduledExecutorService retries=Executors.newSingleThreadScheduledExecutor();
    final ExecutorService filePreparation=Executors.newFixedThreadPool(FilePipeline.PROBE_LIMIT),fileVerification=Executors.newFixedThreadPool(FilePipeline.VERIFICATION_LIMIT),fileTransfers=Executors.newFixedThreadPool(FilePipeline.TRANSFER_LIMIT);
    final ExecutorService sends=Executors.newFixedThreadPool(2);final ScheduledExecutorService scheduler=Executors.newScheduledThreadPool(2);
    final Diagnostics diagnostics;final java.util.concurrent.atomic.AtomicInteger diagnosticPreparing=new java.util.concurrent.atomic.AtomicInteger(),diagnosticVerifying=new java.util.concurrent.atomic.AtomicInteger(),diagnosticVerificationPending=new java.util.concurrent.atomic.AtomicInteger(),diagnosticTransferring=new java.util.concurrent.atomic.AtomicInteger();
    final Transfers transfers;final WebArchive archives;WebServer server;DatagramSocket discovery;volatile boolean running;volatile String notice="服务尚未开启";
    public Engine(Config config,Platform platform){this.config=config;this.platform=platform;diagnostics=new Diagnostics(new File(config.relayDirectory.getParentFile(),"logs"));diagnostics.write(Json.map("event","session_start","diagnostic_schema",2,"version",VERSION,"instance",instance,"preparation_limit",FilePipeline.PROBE_LIMIT,"verification_limit",FilePipeline.VERIFICATION_LIMIT,"transfer_limit",FilePipeline.TRANSFER_LIMIT,"ready_limit",FilePipeline.READY_LIMIT));transfers=new Transfers(this);archives=new WebArchive(this);}
    static long now(){return System.currentTimeMillis();}
    public void start()throws IOException {
        if(running)return;if(!config.receiveDirectory.isDirectory()&&!config.receiveDirectory.mkdirs())throw new IOException("无法创建接收目录");config.relayDirectory.mkdirs();
        String received=config.receiveDirectory.getCanonicalPath(),relay=config.relayDirectory.getCanonicalPath();if(received.equals(relay)||received.startsWith(relay+File.separator))throw new IOException("接收目录不能位于中转缓存中");purgeRelay(config.relayDirectory);
        server=new WebServer(this);server.start();config.port=server.port();running=true;
        try{discovery=new DatagramSocket(null);discovery.setReuseAddress(true);discovery.setBroadcast(true);discovery.bind(new InetSocketAddress(config.discoveryPort));discovery.setSoTimeout(800);Thread thread=new Thread(this::discover,"Chuan discovery");thread.setDaemon(true);thread.start();}catch(IOException error){if(discovery!=null)discovery.close();discovery=null;notice="广播不可用，可使用手动连接："+error.getMessage();}
        final long[] lastResourceSample={0};
        scheduler.scheduleWithFixedDelay(this::networkTick,0,2,TimeUnit.SECONDS);scheduler.scheduleWithFixedDelay(()->{try{long t=now();long interval=(t-diagnostics.lastActivity<15000L)?1000L:30000L;if(t-lastResourceSample[0]<interval)return;lastResourceSample[0]=t;Map<String,Object> fields=platform.diagnosticResources();fields.putAll(Json.map("event","resources","heap_used_bytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory(),"cpu_count",Runtime.getRuntime().availableProcessors(),"preparing",diagnosticPreparing.get(),"verifying",diagnosticVerifying.get(),"verification_pending",diagnosticVerificationPending.get(),"transferring",diagnosticTransferring.get()));diagnostics.write(fields);}catch(Throwable ignored){}},0,1,TimeUnit.SECONDS);scheduler.scheduleWithFixedDelay(()->{try{cleanRelay();}catch(Throwable ignored){}},60,60,TimeUnit.SECONDS);scheduler.scheduleWithFixedDelay(()->{try{synchronized(lock){for(Job job:jobs.values())if(job.retryPending&&!job.paused&&!job.cancelled&&job.state!=3&&job.retryDeadline!=0&&now()>=job.retryDeadline){job.retryExpired=true;for(Socket socket:job.sockets)try{socket.close();}catch(IOException ignored){}state(job,5,"传输失败超时（连续 30 秒无进展）");}}}catch(Throwable ignored){}},250,250,TimeUnit.MILLISECONDS);notice="局域网服务已开启";
    }
    public boolean running(){return running;}
    public void refresh(){announce();}
    public int port(){return config.port;}
    public List<String> addresses(){List<String> out=new ArrayList<>();try{for(NetworkInterface card:Collections.list(NetworkInterface.getNetworkInterfaces()))if(card.isUp()&&!card.isLoopback())for(InetAddress address:Collections.list(card.getInetAddresses()))if(address instanceof Inet4Address&&local(address.getHostAddress()))out.add(address.getHostAddress());}catch(Exception ignored){}return out;}
    static boolean local(String ip){try{InetAddress address=InetAddress.getByName(ip);return address instanceof Inet4Address&&(address.isSiteLocalAddress()||address.isLoopbackAddress()||address.isLinkLocalAddress());}catch(Exception error){return false;}}
    boolean isSelfIp(String ip){return ip!=null&&(ip.startsWith("127.")||addresses().contains(ip));}
    static String parseUserAgentDevice(String ua,String platform){
        String raw=ua==null?"":ua,lower=raw.toLowerCase(Locale.ROOT);
        if(lower.contains("ipad"))return "iPad";
        if(lower.contains("iphone"))return "iPhone";
        if(lower.contains("ipod"))return "iPod";
        int androidAt=lower.indexOf("android");
        if(androidAt>=0){
            int semi=raw.indexOf(';',androidAt);
            if(semi>=0){
                int end=raw.length();
                int s2=raw.indexOf(';',semi+1),p2=raw.indexOf(')',semi+1);
                if(s2>=0&&s2<end)end=s2;if(p2>=0&&p2<end)end=p2;
                String token=raw.substring(semi+1,end).replaceAll("\\s+Build/.*$","").trim();
                String low=token.toLowerCase(Locale.ROOT);
                if(!token.isEmpty()&&token.length()<=48&&!badText(token)&&!token.equals("K")&&!low.equals("android")&&!low.equals("mobile")&&!low.equals("linux")&&!low.equals("wv"))return token;
            }
            return "Android 手机";
        }
        if(lower.contains("harmonyos")||lower.contains("openharmony"))return "HarmonyOS 设备";
        if(lower.contains("windows"))return "Windows 电脑";
        if(lower.contains("macintosh")||lower.contains("mac os x"))return "Mac";
        if(lower.contains("cros"))return "Chromebook";
        if(lower.contains("linux"))return "Linux 电脑";
        if("mobile-web".equals(platform))return "移动设备";
        if("desktop-web".equals(platform))return "电脑设备";
        return "Web 设备";
    }
    static String cleanHostName(String host,String ip){
        if(host==null)return "";
        host=host.trim();
        while(host.endsWith("."))host=host.substring(0,host.length()-1).trim();
        String lower=host.toLowerCase(Locale.ROOT);
        for(String suffix:Arrays.asList(".localdomain",".local",".lan",".home")){
            if(lower.length()>suffix.length()&&lower.endsWith(suffix)){host=host.substring(0,host.length()-suffix.length());break;}
        }
        if(host.isEmpty()||host.equals(ip)||host.length()>48||badText(host)||host.matches("[0-9.]+"))return "";
        return host;
    }
    String browserDefaultName(Session session){
        if(session.name!=null&&!session.name.isEmpty())return session.name;
        if(isSelfIp(session.ip)){
            if("mobile-web".equals(session.platform)&&session.deviceModel!=null&&!session.deviceModel.isEmpty())return session.deviceModel;
            return config.name;
        }
        String resolved=hostNames.getOrDefault(session.ip,"");
        if(!resolved.isEmpty())return resolved;
        if(session.deviceModel!=null&&!session.deviceModel.isEmpty())return session.deviceModel;
        return parseUserAgentDevice(session.userAgent,session.platform);
    }
    void resolveHostNameAsync(String ip){
        if(ip==null||ip.isEmpty()||isSelfIp(ip)||hostNames.size()>=256||hostNames.putIfAbsent(ip,"")!=null)return;
        try{approvals.execute(()->{
            String resolved="";
            try{resolved=cleanHostName(InetAddress.getByName(ip).getCanonicalHostName(),ip);}catch(Exception ignored){}
            hostNames.put(ip,resolved);
            if(!resolved.isEmpty())synchronized(lock){
                for(Session s:sessions.values())if(ip.equals(s.ip)&&(s.name==null||s.name.isEmpty())){
                    Peer p=peers.get(s.id);if(p!=null)p.name=resolved;
                }
            }
        });}catch(RejectedExecutionException ignored){}
    }
    void removeRelayFile(Job job){
        if(job==null||!job.staging||job.direct||job.file==null)return;
        try{
            File file=job.file;String root=config.relayDirectory.getCanonicalPath();
            if(file.getCanonicalPath().startsWith(root+File.separator)){file.delete();}
        }catch(IOException ignored){}
    }
    void networkTick(){if(!running)return;try{
        announce();List<Peer> hosts=new ArrayList<>();synchronized(lock){expire();for(Peer peer:peers.values())if(!peer.browser)hosts.add(peer.copy());}
        if(hosts.isEmpty())return;
        CountDownLatch latch=new CountDownLatch(hosts.size());
        for(Peer peer:hosts){
            Runnable task=()->{try{if(running){probe(peer.ip,peer.port);syncMesh(peer);}}catch(Exception ignored){synchronized(lock){Peer current=peers.get(peer.id);if(current!=null&&now()-current.seen>6000)peers.remove(peer.id);}}finally{latch.countDown();}};
            try{approvals.execute(task);}catch(RejectedExecutionException busy){task.run();}
        }
        try{latch.await(5,TimeUnit.SECONDS);}catch(InterruptedException error){Thread.currentThread().interrupt();}
    }catch(Exception error){notice="网络状态更新失败："+error.getMessage();}}
    void pauseBrowser(Job job,boolean paused,String message){if(paused&&!job.browserPaused){job.resumeActivity=job.activity;job.activity=message;job.browserPaused=true;}else if(!paused&&job.browserPaused){job.activity=job.resumeActivity;job.resumeActivity="";job.browserPaused=false;}}
    void expire(){long time=now();for(Iterator<Map.Entry<String,Session>> it=sessions.entrySet().iterator();it.hasNext();){Session session=it.next().getValue();session.tabs.entrySet().removeIf(tab->time-tab.getValue()>BROWSER_PRESENCE_GRACE);if(session.tabs.isEmpty())peers.remove(session.id);boolean referenced=false;for(Job j:jobs.values())if(j.owner.equals(session.client)||j.recipient.equals(session.client)){referenced=true;break;}if(session.tabs.isEmpty()&&time-session.lastSeen>60*60*1000L&&!referenced)it.remove();}peers.values().removeIf(peer->time-peer.seen>(peer.browser&&peer.owner.isEmpty()?BROWSER_PRESENCE_GRACE:7000));
        for(Job job:jobs.values())if(!job.asyncOfferKey.isEmpty()&&!job.nativeOwner.isEmpty()&&job.state<3){Batch batch=batches.get(job.asyncOfferKey);String senderId=unhex(job.nativeOwner);boolean live=senderId.equals(config.id)||peers.containsKey(senderId);for(Job item:jobs.values())if(!item.requestOnly&&item.nativeOwner.equals(job.nativeOwner)&&item.batchId.equals(job.batchId)&&(item.paused||item.state==2))live=true;if(!live&&batch!=null&&time-batch.touched>45000){job.cancelled=true;transfers.completeOffer(job,Transfers.repeat('0',job.offerItems.size()));job.error="发送端已离线，接收请求已取消";}}
        for(Job job:jobs.values())if(job.announced&&job.state==0&&!job.owner.isEmpty()){Session sender=sessions.get(job.owner);if(sender==null||!sender.openTabs.contains(job.webTab)){job.announced=false;state(job,5,"发送页面已关闭，未收到此文件");}else pauseBrowser(job,sender.tabs.isEmpty(),"等待发送页面恢复");}
        for(Job job:jobs.values())if(!job.asyncOfferKey.isEmpty()&&!job.owner.isEmpty()&&job.state<3){Session sender=sessions.get(job.owner);if(sender==null||!sender.openTabs.contains(job.webTab)){job.cancelled=true;state(job,4,"发送页面已关闭，接收请求已取消");for(Socket socket:job.sockets)try{socket.close();}catch(IOException ignored){}}}
        for(Job job:jobs.values())if(job.direct&&job.state<3){Peer sender=peers.get(job.directSenderId);boolean senderLive=sender!=null&&!sender.browser;if(senderLive)job.directOfflineAt=0;else if(job.directOfflineAt==0)job.directOfflineAt=time;else if(time-job.directOfflineAt>=8000){job.cancelled=true;job.paused=false;job.state=4;job.speed=0;job.error="发送端已离线，传输已取消";job.finished=time;job.activity="";trace(job);}}
        for(Job job:jobs.values())if(job.directOutgoing&&job.state==1&&!job.directGatewayId.isEmpty()){Peer gw=peers.get(job.directGatewayId);boolean gwLive=gw!=null&&!gw.browser;if(gwLive)job.directOfflineAt=0;else if(job.directOfflineAt==0)job.directOfflineAt=time;else if(time-job.directOfflineAt>=8000){job.cancelled=true;job.paused=false;job.state=4;job.speed=0;job.error="Web 服务主机已离线，传输已取消";job.finished=time;job.activity="";trace(job);}}
        for(Job job:jobs.values())if(!job.recipient.isEmpty()&&(job.state==1||(job.direct&&job.state==2))){Session session=sessions.get(job.recipient);if(session==null||session.openTabs.isEmpty()){job.cancelled=true;state(job,4,"接收页面已关闭");if(job.direct)transfers.sendDirectControl(job,"cancel");}else if(job.state==1)pauseBrowser(job,session.tabs.isEmpty(),"等待接收页面恢复");}
        for(Job job:jobs.values())if(job.announced&&job.state==0&&!job.nativeOwner.isEmpty()){long touched=job.started;for(Batch batch:batches.values())if(batch.owner.equals(job.nativeOwner)&&batch.id.equals(job.batchId))touched=Math.max(touched,batch.touched);boolean active=false;for(Job other:jobs.values())if(other!=job&&other.nativeOwner.equals(job.nativeOwner)&&other.batchId.equals(job.batchId)&&(other.paused||(!other.announced&&other.state<3)))active=true;if(time-touched>45000&&!active){job.announced=false;state(job,5,"发送端已离线或停止，未收到剩余文件");}}
        batches.values().removeIf(batch->{if(time-batch.touched<=24*60*60*1000L)return false;for(Job j:jobs.values())if(j.batchId.equals(batch.id)&&(j.paused||j.state<3))return false;return true;});
        jobs.values().removeIf(job->job.state>=3&&(job.removed||job.nativeHidden&&job.batchId.isEmpty()&&job.asyncOfferKey.isEmpty()&&job.owner.isEmpty()&&job.recipient.isEmpty()));
        if(jobs.size()>500){int excess=jobs.size()-500;for(Iterator<Job> it=jobs.values().iterator();it.hasNext()&&excess>0;){Job j=it.next();if(j.state>=3&&!j.paused&&!j.retryPending&&j.asyncOfferKey.isEmpty()&&(j.nativeHidden||j.removed)&&j.finished!=0&&time-j.finished>30*60*1000L){it.remove();excess--;}}}
    }
    void purgeRelay(File file){try{String root=config.relayDirectory.getCanonicalPath(),path=file.getCanonicalPath();if(!path.equals(root)&&!path.startsWith(root+File.separator))return;if(file.isDirectory()){File[] children=file.listFiles();if(children!=null)for(File child:children)purgeRelay(child);}if(!path.equals(root)&&!(file.getName().startsWith(".chuan-resume-")&&file.getName().endsWith(".part")))file.delete();}catch(IOException ignored){}}
    void cleanRelay(){Map<File,List<Job>> files=new HashMap<>();Set<File> protectedFiles=new HashSet<>();synchronized(lock){for(Job job:jobs.values())if(job.staging&&job.file!=null){files.computeIfAbsent(job.file,key->new ArrayList<>()).add(job);if(job.state<3||job.finished==0||now()-job.finished<600000)protectedFiles.add(job.file);}}
        for(Map.Entry<File,List<Job>> entry:files.entrySet())if(!protectedFiles.contains(entry.getKey()))try{File file=entry.getKey();String root=config.relayDirectory.getCanonicalPath();if(file.getCanonicalPath().startsWith(root+File.separator)&&(!file.exists()||file.delete()))synchronized(lock){for(Job job:entry.getValue())job.removed=true;}}catch(IOException ignored){}
    }
    void announce(){if(discovery==null)return;byte[] ad=("CHUAN1|"+config.id+"|"+config.port+"|"+hex(config.name)).getBytes(StandardCharsets.UTF_8),query="CHUAN_DISCOVER1".getBytes(StandardCharsets.US_ASCII);Set<InetAddress> broadcasts=new HashSet<>();try{broadcasts.add(InetAddress.getByName("255.255.255.255"));for(NetworkInterface card:Collections.list(NetworkInterface.getNetworkInterfaces()))if(card.isUp()&&!card.isLoopback())for(InterfaceAddress address:card.getInterfaceAddresses())if(address.getBroadcast()!=null)broadcasts.add(address.getBroadcast());for(InetAddress address:broadcasts){discovery.send(new DatagramPacket(ad,ad.length,address,config.discoveryPort));discovery.send(new DatagramPacket(query,query.length,address,config.discoveryPort));}}catch(Exception ignored){}}
    void discover(){byte[] bytes=new byte[1400];while(running&&discovery!=null&&!discovery.isClosed())try{DatagramPacket packet=new DatagramPacket(bytes,bytes.length);discovery.receive(packet);String ip=packet.getAddress().getHostAddress();if(!local(ip))continue;String message=new String(bytes,0,packet.getLength(),StandardCharsets.UTF_8);if(message.equals("CHUAN_DISCOVER1")){byte[] reply=("CHUAN1|"+config.id+"|"+config.port+"|"+hex(config.name)).getBytes(StandardCharsets.UTF_8);discovery.send(new DatagramPacket(reply,reply.length,packet.getAddress(),packet.getPort()));continue;}String[] parts=message.split("\\|",4);if(parts.length!=4||!parts[0].equals("CHUAN1")||parts[1].equals(config.id)||parts[1].isEmpty()||parts[1].length()>64)continue;int port=Integer.parseInt(parts[2]);String name=unhex(parts[3]);if(port<1024||port>65535||name.length()>64||badText(name))continue;synchronized(lock){if(peers.size()<128&&!peers.containsKey(parts[1])){Peer peer=new Peer(parts[1],name,ip,port);peer.reachable=false;peers.put(peer.id,peer);}}}catch(SocketTimeoutException ignored){}catch(Exception ignored){}}
    Map<String,String> identity(Peer peer){Map<String,String> headers=new LinkedHashMap<>();headers.put("X-Chuan-Id",hex(config.id));headers.put("X-Chuan-Sender",hex(config.name));headers.put("X-Chuan-Port",String.valueOf(config.port));headers.put("X-Chuan-Platform","android");if(peer!=null)headers.put("X-Chuan-Server",peer.owner.isEmpty()?peer.id:peer.owner);return headers;}
    String request(Peer peer,String method,String path,Map<String,String> extra,String body,int timeout)throws IOException {
        return request(peer,method,path,extra,body,timeout,null);
    }
    String request(Peer peer,String method,String path,Map<String,String> extra,String body,int timeout,Job control)throws IOException {
        return request(peer,method,path,extra,body,timeout,control,null);
    }
    String request(Peer peer,String method,String path,Map<String,String> extra,String body,int timeout,Job control,OutputStream waitingOutput)throws IOException {
        String address=peer.gateway.isEmpty()?peer.ip:peer.gateway;Socket socket=connect(address,peer.port,timeout);sockets.add(socket);if(control!=null)control.sockets.add(socket);try(Socket held=socket){
            Map<String,String> headers=identity(peer);headers.putAll(extra);byte[] payload=body.getBytes(StandardCharsets.UTF_8);OutputStream out=socket.getOutputStream();StringBuilder request=new StringBuilder(method+" "+path+" HTTP/1.1\r\nHost: "+address+":"+peer.port+"\r\nConnection: close\r\nContent-Length: "+payload.length+"\r\n");for(Map.Entry<String,String> header:headers.entrySet())request.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");ascii(out,request+"\r\n");out.write(payload);out.flush();InputStream in=new BufferedInputStream(socket.getInputStream());Header result=header(in);while(result.status()==102){if(waitingOutput!=null)ascii(waitingOutput,"HTTP/1.1 102 Processing\r\n\r\n");result=header(in);}String answer=new String(read(in,result.length(),1048576),StandardCharsets.UTF_8);if(result.status()!=200&&!((path.equals("/api/copy-probe")||path.equals("/api/copy-check"))&&result.status()==208)&&!(path.equals("/api/offer")&&result.status()==202))throw new IOException("HTTP "+result.status()+"："+answer);return answer;
        }finally{sockets.remove(socket);if(control!=null)control.sockets.remove(socket);}
    }
    Socket connect(String address,int port,int timeout)throws IOException{if(!local(address))throw new IOException("目标地址不属于 IPv4 局域网");Socket socket=new Socket();socket.connect(new InetSocketAddress(address,port),4000);socket.setSoTimeout(timeout);socket.setTcpNoDelay(true);return socket;}
    Peer probe(String ip,int port)throws IOException {Peer address=new Peer("","",ip,port);String data=request(address,"GET","/api/info",Collections.emptyMap(),"",4000);Map<String,Object> info=Json.object(data);String id=Json.string(info,"id","");if(id.isEmpty()||id.length()>64||Json.number(info,"protocol",0)!=1)throw new IOException("目标不支持传输协议");if(id.equals(config.id))throw new IOException("不能连接本机");String kind=Json.string(info,"platform","");String resolvedPlatform=kind.equals("windows")||kind.equals("android")?kind:"";String decodedName=unhex(Json.string(info,"nameHex",""));if(decodedName.isEmpty())decodedName=resolvedPlatform.equals("windows")?"Windows 电脑":resolvedPlatform.equals("android")?"Android 手机":ip;Peer peer=new Peer(id,decodedName,ip,(int)Json.number(info,"port",port));peer.instance=Json.string(info,"instance","");peer.platform=resolvedPlatform;synchronized(lock){if(peers.size()<128||peers.containsKey(id))peers.put(id,peer);}return peer;}
    static boolean badText(String s){return s.indexOf('\r')>=0||s.indexOf('\n')>=0||s.indexOf('|')>=0;}
    public void addPeer(String address){sends.execute(()->{try{String[] parts=address.trim().split(":");if(parts.length>2)throw new IOException("请输入 IPv4 地址和端口");int p=parts.length==2?Integer.parseInt(parts[1]):45871;if(p<1024||p>65535)throw new IOException("端口须在 1024 至 65535 之间");probe(parts[0],p);notice="设备已连接";}catch(Exception error){notice="连接失败："+error.getMessage();}});}
    void observe(Header header,String ip){try{String id=unhex(header.get("x-chuan-id")),name=unhex(header.get("x-chuan-sender"));int port=(int)number(header.get("x-chuan-port"));if(id.isEmpty()||id.equals(config.id)||id.startsWith("web:")||id.length()>64||name.length()>64||badText(name)||port<1024||port>65535)return;synchronized(lock){if(peers.size()<128||peers.containsKey(id)){Peer current=peers.get(id);String kind=header.get("x-chuan-platform");String resolvedPlatform=kind.equals("windows")||kind.equals("android")?kind:current==null?"":current.platform;String fallback=resolvedPlatform.equals("windows")?"Windows 电脑":resolvedPlatform.equals("android")?"Android 手机":ip;Peer next=new Peer(id,name.isEmpty()?(current!=null&&!current.name.isEmpty()?current.name:fallback):name,ip,port);next.platform=resolvedPlatform;if(current!=null&&current.reachable&&current.port==port&&now()-current.seen<6000){next.ip=current.ip;next.instance=current.instance;}peers.put(id,next);}}}catch(Exception ignored){}}
    String leader(){String leader=config.id;for(Peer peer:peers.values())if(!peer.browser&&now()-peer.seen<6000&&peer.id.compareTo(leader)<0)leader=peer.id;return leader;}
    String mesh(String ledger){synchronized(lock){expire();String leader=leader();
        StringBuilder out=new StringBuilder("L "+hex(leader)+"\n");for(Session session:sessions.values())if(!session.tabs.isEmpty())out.append("B ").append(hex(session.id)).append(' ').append(hex(browserDefaultName(session))).append(' ').append(session.ip).append(' ').append(session.platform).append(' ').append(session.directoryReceive?"D":"-").append('\n');return out.toString();}}
    void syncMesh(Peer peer)throws IOException {String response=request(peer,"POST","/api/mesh",Collections.emptyMap(),"",4000);synchronized(lock){Set<String> live=new HashSet<>();for(String line:response.split("\n"))try{String[] parts=line.split(" +");
        if(parts[0].equals("B")&&parts.length>=4&&parts.length<=6&&local(parts[3])){String id=unhex(parts[1]),name=unhex(parts[2]);if(!id.startsWith("web:")||id.length()>128||name.length()>64||name.indexOf('\r')>=0||name.indexOf('\n')>=0)continue;String platform=parts.length>=5&&(parts[4].equals("mobile-web")||parts[4].equals("desktop-web"))?parts[4]:"web";if(name.isEmpty())name=platform.equals("mobile-web")?"移动设备":platform.equals("desktop-web")?"电脑设备":"Web 设备";Peer browser=new Peer(id,name,parts[3],peer.port);browser.browser=true;browser.directoryReceive=parts.length==6&&parts[5].equals("D");browser.platform=platform;browser.owner=peer.id;browser.gateway=peer.ip;Peer old=peers.get(id);if((old==null&&peers.size()<256)||old!=null&&old.owner.equals(peer.id)){peers.put(id,browser);live.add(id);}}
        }catch(Exception ignored){}peers.values().removeIf(item->item.owner.equals(peer.id)&&!live.contains(item.id));}}
    Peer peer(String id)throws IOException {synchronized(lock){Peer peer=peers.get(id);if(peer==null||now()-peer.seen>(peer.browser&&peer.owner.isEmpty()?BROWSER_PRESENCE_GRACE:7500))throw new IOException("目标设备已离线");return peer.copy();}}
    Job job(String name,String peer,long total,boolean receiving)throws IOException {synchronized(lock){if(jobs.size()>=100000)throw new IOException("任务数量达到上限，请清理已结束记录");Job job=new Job(nextJob.getAndIncrement(),name,peer,total,receiving);jobs.put(job.id,job);return job;}}
    String publish(Job job)throws IOException{long start=System.nanoTime();try{return platform.saved(job);}finally{diagnostics.write(Json.map("event","storage_publish","id",job.id,"batch_id",job.batchId,"upload_id",job.upload,"client_id",job.owner,"recipient_id",job.recipient,"path",job.name,"elapsed_ms",(System.nanoTime()-start)/1000000.0,"external_storage",platform.externalStorage()));}}
    public File exportDiagnostics()throws IOException{return exportDiagnostics("");}
    File exportDiagnostics(String client)throws IOException{File directory=new File(config.relayDirectory.getParentFile(),"diagnostic-exports");directory.mkdirs();File file=new File(directory,"Chuan-diagnostics-"+UUID.randomUUID()+".jsonl");diagnostics.export(file,client);return file;}
    void trace(Job job){trace(job,false);}
    void trace(Job job,boolean sample){synchronized(lock){long tick=System.nanoTime()/1000000;String curActivity=job.activity==null?"":job.activity,curError=job.error==null?"":job.error;String prevPhase=job.tracePhase==null?"":job.tracePhase,prevError=job.traceError==null?"":job.traceError;boolean changed=job.traceState!=job.state||!prevPhase.equals(curActivity)||!prevError.equals(curError);if(!changed&&(!sample||tick-job.traceSample<1000))return;if(job.traceCreated==0)job.traceCreated=tick;
        diagnostics.write(Json.map("event",changed?"file_phase":"file_sample","id",job.id,"batch_id",job.batchId,"upload_id",job.upload,"folder_id",job.folderId,"client_id",job.owner,"recipient_id",job.recipient,"path",job.name,"peer",job.peer,"receiving",job.receiving,"directory",job.directory,"state",job.state,"phase",curActivity,"previous_phase",prevPhase,"previous_state",job.traceState,"previous_ms",job.traceAt==0?0:tick-job.traceAt,"elapsed_ms",tick-job.traceCreated,"done_bytes",job.done,"total_bytes",job.total,"interval_ms",job.traceSample==0?0:tick-job.traceSample,"interval_bytes",Math.max(0,job.done-job.traceBytes),"skipped",job.skipped,"retry_pending",job.retryPending,"error",curError));
        if(changed){job.traceAt=tick;job.traceState=job.state;job.tracePhase=curActivity;job.traceError=curError;}job.traceSample=tick;job.traceBytes=job.done;
    }}
    void pipeline(Job job,String phase,int ready){diagnostics.write(Json.map("event","pipeline","batch_id",job.batchId,"upload_id",job.upload,"id",job.id,"path",job.name,"client_id",job.owner,"recipient_id",job.recipient,"phase",phase,"preparing",diagnosticPreparing.get(),"verifying",diagnosticVerifying.get(),"verification_pending",diagnosticVerificationPending.get(),"transferring",diagnosticTransferring.get(),"ready",ready,"preparation_limit",FilePipeline.PROBE_LIMIT,"verification_limit",FilePipeline.VERIFICATION_LIMIT,"transfer_limit",FilePipeline.TRANSFER_LIMIT,"ready_limit",FilePipeline.READY_LIMIT));}
    void state(Job job,int state,String error){boolean pushDirect;String safeError=error==null?"":error;synchronized(lock){if(job.cancelled&&state<3)state=4;if(state==2&&job.state!=2){job.started=now();job.progressAt=job.started;job.progressBytes=0;}if(state==3||state==4){job.paused=false;job.remotePaused=false;}job.state=state;job.error=job.retryExpired&&state==5?"传输失败超时（自动重试已达 30 秒）":safeError;if(state>=3){job.finished=now();job.activity="";}job.awaitingApproval=false;trace(job);lock.notifyAll();pushDirect=job.directOutgoing;}if(pushDirect)transfers.pushDirectStatus(job);}
    void progress(Job job,long bytes)throws IOException {if(job.cancelled||job.retryExpired||!running)throw new IOException("传输已取消");boolean pushDirect=false;synchronized(lock){if(job.retryPending&&bytes>job.done)job.retryDeadline=now()+30000;job.done=bytes;trace(job,true);long time=now();if(time-job.progressAt>=150){job.speed=(bytes-job.progressBytes)*1000.0/Math.max(1,time-job.progressAt);job.progressAt=time;job.progressBytes=bytes;}if(job.directOutgoing&&(time-job.lastDirectPushMs>=500||bytes>=job.total))pushDirect=true;}if(pushDirect)transfers.pushDirectStatus(job);}
    public void send(String target,List<Source> files){send(target,files,false);}
    public boolean requiresArchive(String target){synchronized(lock){Peer peer=peers.get(target);return !config.zipFolders&&peer!=null&&peer.browser&&!peer.directoryReceive;}}
    public void send(String target,List<Source> files,boolean forceZip){try{Peer peer=peer(target);sends.execute(()->transfers.send(peer,files,forceZip));}catch(Exception error){notice=error.getMessage();}}
    public void retry(long id){try{
        Job previous;Peer destination;synchronized(lock){previous=jobs.get(id);destination=previous==null?null:peer(previous.target);}
        if(previous!=null&&previous.state==5&&!previous.receiving&&previous.source!=null&&!previous.retryPending&&previous.offerApproved&&!previous.nativeHidden&&!Transfers.permanent(previous.error)){Job replacement; synchronized(lock){replacement=job(previous.name,previous.peer,previous.total,false);replacement.source=previous.source;replacement.archivePlan=previous.archivePlan;replacement.directory=previous.directory;replacement.target=previous.target;replacement.batchId=previous.batchId;replacement.upload=previous.upload;replacement.item=previous.item;replacement.folderId=previous.folderId;replacement.folderName=previous.folderName;replacement.folderCount=previous.folderCount;replacement.folderTotal=previous.folderTotal;replacement.displaySender=previous.displaySender;replacement.storageKey=previous.storageKey;replacement.archiveSources=previous.archiveSources;replacement.offerApproved=previous.offerApproved;previous.nativeHidden=true;}transfers.queueRetry(destination,replacement);return;}
        final List<Source> files=new ArrayList<>();final Job selected;final Peer target;
        synchronized(lock){selected=jobs.get(id);if(selected==null||selected.receiving||!selected.owner.isEmpty()||selected.source==null||selected.state<4||selected.retryPending)throw new IOException("此发送记录暂时无法重试");target=peer(selected.target);
            for(Job job:jobs.values())if(job.target.equals(selected.target)&&job.source!=null&&job.state<3&&(job.source==selected.source||!selected.folderId.isEmpty()&&job.folderName.equals(selected.folderName)))throw new IOException("此项目已有进行中的发送任务");
            for(Job job:jobs.values())if(job.id==id||!selected.folderId.isEmpty()&&job.folderId.equals(selected.folderId)&&job.batchId.equals(selected.batchId)){if(!job.archiveSources.isEmpty())files.addAll(job.archiveSources);else if(job.source!=null)files.add(job.source);}
            selected.retryPending=true;
        }
        sends.execute(()->{try{transfers.send(target,files);}finally{synchronized(lock){selected.retryPending=false;}}});
    }catch(Exception error){notice="重试失败："+error.getMessage();}}
    public void decide(long id,String selection){synchronized(lock){Job job=jobs.get(id);if(job==null||!job.awaitingApproval||!selection.matches("[01-]+")||selection.length()!=job.offerItems.size())return;
        if(!job.asyncOfferKey.isEmpty())transfers.completeOffer(job,selection);
        else {String previous=job.selection==null?Transfers.repeat('-',selection.length()):job.selection;StringBuilder merged=new StringBuilder(previous);for(int i=0;i<selection.length();i++)if(previous.charAt(i)=='-'&&selection.charAt(i)!='-')merged.setCharAt(i,selection.charAt(i));job.selection=merged.toString();job.awaitingApproval=job.selection.indexOf('-')>=0;}lock.notifyAll();}}
    public void pause(long id,boolean paused){List<Job> changed=new ArrayList<>();synchronized(lock){Job first=jobs.get(id);if(first==null)return;for(Job job:jobs.values())if(job==first||!first.folderId.isEmpty()&&job.folderId.equals(first.folderId)&&job.batchId.equals(first.batchId)&&job.receiving==first.receiving){if(job.cancelled||job.state==3||job.state==6)continue;job.paused=paused;job.remotePaused=false;job.speed=0;if(!paused&&(job.direct||job.directOutgoing||(!job.recipient.isEmpty()&&(job.source!=null||job.archivePlan!=null))))job.state=1;if(!paused){job.retryExpired=false;if(job.retryPending)job.retryDeadline=now()+30000;}changed.add(job);if(paused)for(Socket socket:job.sockets)try{socket.close();}catch(IOException ignored){}trace(job);}lock.notifyAll();}
        for(Job job:changed){
            if(job.direct)transfers.sendDirectControl(job,paused?"pause":"resume");
            if(job.directOutgoing)transfers.pushDirectStatus(job);
            if(!job.receiving&&!job.target.isEmpty())sends.execute(()->{try{Peer peer=peer(job.target);if(peer.browser)return;Map<String,String> fields=new HashMap<>();fields.put("X-Chuan-Batch",job.batchId);fields.put("X-Chuan-Paused",paused?"1":"0");request(peer,"POST","/api/pause-upload/"+job.upload,fields,"",4000);}catch(IOException ignored){}});
        }
    }
    public void cancel(long id){List<Job> cancelled=new ArrayList<>();synchronized(lock){Job selected=jobs.get(id);if(selected==null)return;for(Job job:jobs.values())if(job.id==id||(!selected.folderId.isEmpty()&&selected.folderId.equals(job.folderId)&&selected.folderName.equals(job.folderName)&&selected.batchId.equals(job.batchId)&&selected.owner.equals(job.owner)&&selected.recipient.equals(job.recipient)&&selected.receiving==job.receiving&&selected.peer.equals(job.peer))){if(!job.folderId.isEmpty())job.folderStopped=true;if(job.state>=3&&!job.paused&&!job.retryPending)continue;job.cancelled=true;job.paused=false;job.remotePaused=false;job.announced=false;job.state=4;job.error=job.receiving?"接收端已取消本次传输":"发送已取消";job.finished=now();job.activity="";job.awaitingApproval=false;trace(job);cancelled.add(job);if(!job.owner.isEmpty()||!job.nativeOwner.isEmpty())for(Batch batch:batches.values())if(batch.key.endsWith(":"+(job.owner.isEmpty()?job.nativeOwner:job.owner)+":"+job.batchId))batch.cancelledItems.add(job.item);for(Socket socket:job.sockets)try{socket.close();}catch(IOException ignored){}}lock.notifyAll();}
        for(Job job:cancelled){
            if(job.direct)transfers.sendDirectControl(job,"cancel");
            if(job.directOutgoing)transfers.pushDirectStatus(job);
            if(job.staging&&!job.direct)removeRelayFile(job);
        }
    }
    Set<String> busyBatches(){Set<String> active=new HashSet<>();for(Job job:jobs.values())if(job.paused||job.state<3||job.retryPending)active.add(job.batchId);return active;}
    public void clear(){synchronized(lock){Set<String> active=busyBatches();for(Job job:jobs.values())if(!job.paused&&job.state>=3&&!active.contains(job.batchId)&&(job.asyncOfferKey.isEmpty()||job.requestOnly))job.nativeHidden=true;}}
    public void delete(long id){sends.execute(()->{Job selected;synchronized(lock){selected=jobs.get(id);}if(selected==null||selected.state<3||selected.paused)return;List<Job> removed=new ArrayList<>();synchronized(lock){for(Job job:jobs.values())if(job.id==id||(!selected.folderId.isEmpty()&&job.folderId.equals(selected.folderId)&&job.folderName.equals(selected.folderName)&&job.batchId.equals(selected.batchId)&&job.owner.equals(selected.owner)&&job.recipient.equals(selected.recipient)&&job.receiving==selected.receiving&&job.peer.equals(selected.peer)))removed.add(job);}for(Job job:removed)try{if(job.receiving&&!job.staging&&!job.directory&&!job.skipped){platform.deleted(job);if(job.file!=null&&job.file.exists()&&!job.file.delete())throw new IOException("无法删除接收文件");}synchronized(lock){job.removed=true;job.nativeHidden=true;}}catch(Exception error){notice="删除失败："+error.getMessage();}});}
    public void note(String ip,String value){if(value.length()>48||badText(value))return;synchronized(lock){notes.put(ip,value);}}
    public void ping(String target){sends.execute(()->{try{pingNow(peer(target));notice="Ping 已送达";}catch(Exception error){notice="Ping 失败："+error.getMessage();}});}
    void pingNow(Peer peer)throws IOException {if(peer.browser&&peer.owner.isEmpty()){Session selected=null;long sequence;synchronized(lock){for(Session session:sessions.values())if(session.id.equals(peer.id)&&!session.tabs.isEmpty())selected=session;if(selected==null)throw new IOException("浏览器已离线");sequence=++selected.ping;selected.pingAt=now();}long deadline=now()+3500;while(now()<deadline&&running){synchronized(lock){if(selected.ack>=sequence)return;}try{Thread.sleep(40);}catch(InterruptedException error){Thread.currentThread().interrupt();throw new IOException(error);}}throw new IOException("浏览器未确认");}request(peer,"POST","/api/ping",Collections.singletonMap("X-Chuan-Target",hex(peer.id)),"",4500);}
    public void configure(String name,boolean autoReceive,boolean share,long maxFiles,long maxBytes){if(name.trim().isEmpty()||name.length()>64||badText(name)||maxFiles<0||maxBytes<0)throw new IllegalArgumentException("设置参数无效");synchronized(lock){config.name=name.trim();config.autoReceive=autoReceive;config.shareSoftware=share;config.maxFiles=maxFiles;config.maxBytes=maxBytes;}platform.settingsChanged(config);announce();}
    public Job find(long id){synchronized(lock){return jobs.get(id);}}
    public static String stateText(int state){return new String[]{"等待发送","等待接收","传输中","已完成","已取消","传输失败","已拒绝"}[Math.max(0,Math.min(6,state))];}
    Map<String,Object> itemJson(Item item){return Json.map("name",item.name,"folder",item.folder,"count",String.valueOf(item.count),"total",String.valueOf(item.total));}
    Map<String,Object> jobJson(Job job,Session session){boolean retrying=job.retryPending&&!job.retryExpired&&!job.cancelled&&job.state!=3;boolean own=session!=null&&job.owner.equals(session.client),recipient=session!=null&&job.recipient.equals(session.client);boolean receiving=recipient||(!own&&job.receiving);String remote=job.peer;if(own&&!job.target.isEmpty()){Peer target=peers.get(job.target);remote=job.target.equals(config.id)?config.name:target==null?"目标设备":target.name;}else if(recipient){remote=job.displaySender.isEmpty()?config.name:job.displaySender;}return Json.map("id",String.valueOf(job.id),"name",job.name,"peer",remote,"total",job.total,"done",job.done,"speed",job.state==2?job.speed:0,"paused",job.paused,"state",job.paused?1:retrying?1:job.state,"activity",job.paused?"已暂停，已接收数据已保留":job.state<3?job.activity:"","stateText",job.paused?"已暂停，已接收数据已保留":retrying?"独立通道自动重试中":job.skipped?"内容相同，已跳过":job.state<3&&!job.activity.isEmpty()?job.activity:job.state==1&&!receiving?"等待对方确认":stateText(job.state),"receiving",receiving,"target",job.target.isEmpty()?config.id:job.target,"canRetry",!receiving&&job.owner.isEmpty()&&job.source!=null&&job.state>=4&&!job.retryPending,"groupScope",job.storageKey,"batchId",job.batchId,"directory",job.directory,"skipped",job.skipped,"folderStopped",job.folderStopped,"folderId",job.folderId,"folderName",job.folderName,"folderCount",job.folderCount,"folderTotal",job.folderTotal,"canDelete",own,"removed",job.removed,"uploadKey",own?job.upload:"","stage",own?job.stage:"","fileId",String.valueOf(job.id),"error",job.error,"parallelDownload",job.direct&&job.directParallel&&recipient,"publicUri",session==null?job.publicUri:"");}
    Map<String,Object> handoff(Job job,Session session){
        if(!job.requestOnly||job.state!=3||job.cancelled||job.selection==null||job.selection.indexOf('1')<0)return null;
        if(!job.recipient.isEmpty()&&(session==null||!job.recipient.equals(session.client)))return null;
        if(session==null&&job.nativeHidden)return null;
        if(session!=null&&job.hiddenClients.contains(session.client))return null;
        if(!job.target.isEmpty()&&!job.target.equals(config.id)&&job.recipient.isEmpty())return null;
        String selfHex=hex(config.id);
        for(Job other:jobs.values()){
            if(other.requestOnly||!other.batchId.equals(job.batchId))continue;
            boolean received=other.receiving&&other.owner.equals(job.owner)&&other.nativeOwner.equals(job.nativeOwner);
            boolean localDelivery=!other.receiving&&!job.recipient.isEmpty()&&other.recipient.equals(job.recipient)&&job.owner.isEmpty()&&other.owner.isEmpty()&&job.nativeOwner.equals(selfHex);
            if(received||localDelivery)return null;
        }
        Map<String,Object> view=jobJson(job,session);long total=0;int count=0;String name="";for(int i=0;i<job.offerItems.size();i++)if(job.selection.charAt(i)=='1'){Item item=job.offerItems.get(i);if(count++==0)name=item.name;total+=item.total;}
        view.put("name",name+(count>1?" 等 "+count+" 项":""));view.put("total",total);view.put("done",0);view.put("state",1);view.put("activity","已接收，等待发送端开始");view.put("stateText","已接收，等待发送端开始");return view;
    }
    public Map<String,Object> snapshot(){synchronized(lock){expire();List<Object> peerList=new ArrayList<>(),jobList=new ArrayList<>(),requests=new ArrayList<>();for(Peer peer:peers.values())peerList.add(Json.map("id",peer.id,"name",peer.name,"ip",peer.ip,"port",peer.port,"browser",peer.browser,"platform",peer.platform,"directoryReceive",peer.directoryReceive,"owner",peer.owner,"note",notes.getOrDefault(peer.ip,"")));for(Job job:jobs.values()){if(job.awaitingApproval&&job.recipient.isEmpty()){List<Object> items=new ArrayList<>();for(Item item:job.offerItems)items.add(itemJson(item));requests.add(Json.map("id",job.id,"sender",job.peer,"selection",job.selection==null?"":job.selection,"items",items));}Map<String,Object> accepted=handoff(job,null);if(accepted!=null)jobList.add(accepted);else if(!job.requestOnly&&!job.nativeHidden&&!job.removed&&!job.staging)jobList.add(jobJson(job,null));}return Json.map("id",config.id,"instance",instance,"version",VERSION,"name",config.name,"port",config.port,"addresses",addresses(),"running",running,"notice",notice,"zipFolders",config.zipFolders,"autoReceive",config.autoReceive,"shareSoftware",config.shareSoftware,"maxFiles",config.maxFiles,"maxBytes",config.maxBytes,"directory",config.receiveDirectory.getAbsolutePath(),"peers",peerList,"jobs",jobList,"requests",requests,"ping",now()-pingAt<4000?ping:0);}}
    @Override public void close(){
        if(running){
            List<Peer> hosts=new ArrayList<>();
            synchronized(lock){for(Peer peer:peers.values())if(!peer.browser)hosts.add(peer.copy());}
            for(Peer peer:hosts)try{request(peer,"POST","/api/leave",Collections.emptyMap(),"",800);}catch(IOException ignored){}
        }
        running=false;archives.close();if(discovery!=null)discovery.close();if(server!=null)server.close();for(Socket socket:sockets)try{socket.close();}catch(IOException ignored){}synchronized(lock){for(Job job:jobs.values())if(job.state<3){job.cancelled=true;state(job,4,"服务已停止");}lock.notifyAll();}scheduler.shutdownNow();approvals.shutdownNow();sends.shutdownNow();filePreparation.shutdownNow();fileVerification.shutdownNow();fileTransfers.shutdownNow();retries.shutdownNow();purgeRelay(config.relayDirectory);diagnostics.close();notice="局域网服务已停止";
    }
}
