package com.dilekci.worldtv;

import java.text.Normalizer;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * FINAL 146: read-only channel-name metadata parser and filter.
 * Ported from the user-supplied Scanner FINAL 186 MainActivity.java.
 * No network calls, playback, database writes or file transfer.
 */
final class CommonAiCatalog146 {
    private CommonAiCatalog146() {}
    static final class CommonAiCommand {
        private static final Locale TR=new Locale("tr","TR");
        private static final String B="(?<![a-z0-9])", E="(?![a-z0-9])";
        private static final Set<String> CODES=new HashSet<>(Arrays.asList(Locale.getISOCountries()));
        private static final Set<String> SAFE=words("haber belgesel eğitim yerel ulusal");
        private static final Set<String> DIRECTORY=words("haber belgesel eğitim yerel ulusal film dizi çocuk spor müzik genel eğlence kültür bilim");
        private static final Set<String> NEUTRAL=words("simdi bana lutfen bul ara goster listele getir ve ile tv televizyon kanal kanallar kanallari kanallarini yayin yayinlari yayinlarini kategori kategoriler kategorileri tum butun hepsi all kayitli izinli onayli mevcut kayitlari kayitlar kayit nin nun in un daki deki ulkeye ulkelere gore olarak en az uzeri olanlari olan minimum cozunurluk kalite kalitesinde olculen dogrulanmis");
        private static final Map<String,String[]> STEMS=new LinkedHashMap<>();
        private static final Map<String,String[]> REGIONS=new LinkedHashMap<>();
        private static final List<Alias> ALIASES=new ArrayList<>();
        private static final String[] SUFFIX={"","lar","ler","lari","leri","larini","lerini","i","u"};
        private static final java.util.regex.Pattern GLOBAL=pattern("tum dunya|butun dunya|dunya geneli[a-z]*|dunya capinda|dunya ulkeleri[a-z]*|tum ulkeler[a-z]*|butun ulkeler[a-z]*|worldwide|all countries|global");
        private static final java.util.regex.Pattern ALL=pattern("(?:tum|butun|all)\\s+(?:kategoriler[a-z]*|categories)");
        private static final java.util.regex.Pattern MARKED=pattern("kayitli[a-z]*|izinli[a-z]*|onayli[a-z]*|mevcut|olculen|dogrulanmis|kalite[a-z]*");
        private static final java.util.regex.Pattern BLOCK=pattern("18\\+|xxx|adult|porn[a-z]*|erotik|yetiskin[a-z]*");
        private static final java.util.regex.Pattern EXCLUDE=pattern("haric|disinda|olmasin|istemiyorum|istemedigim|degil|without|except|exclude|not");
        private static final java.util.regex.Pattern EDUCATION=pattern("egitim(?:i|ler|leri)?");
        private static final java.util.regex.Pattern[] QUALITY={pattern("4k|uhd|2160p"),pattern("full[ -]?hd|fhd|1080p"),pattern("hd|720p")};
        private static final int[] HEIGHTS={2160,1080,720};
        static {
            STEMS.put("yerel",new String[]{"yerel","local","regional","bolgesel"});
            STEMS.put("ulusal",new String[]{"ulusal","national"});
            STEMS.put("belgesel",new String[]{"belgesel","documentary","documentaries"});
            STEMS.put("film",new String[]{"film","sinema","movie","movies","films"});
            STEMS.put("dizi",new String[]{"dizi","series"});
            STEMS.put("çocuk",new String[]{"cocuk","kids","children"});
            STEMS.put("spor",new String[]{"spor","sport","sports"});
            STEMS.put("haber",new String[]{"haber","news"});
            STEMS.put("müzik",new String[]{"muzik","music"});
            STEMS.put("genel",new String[]{"genel","general"});
            STEMS.put("eğlence",new String[]{"eglence","entertainment"});
            STEMS.put("kültür",new String[]{"kultur","culture"});
            STEMS.put("bilim",new String[]{"bilim","science"});
            // Directory geography; transcontinental countries can be included in both scopes.
            REGIONS.put("kuzey amerika",new String[]{"Kuzey Amerika","US","CA","MX","AG","AI","AW","BB","BL","BM","BQ","BS","BZ","CR","CU","CW","DM","DO","GD","GL","GP","GT","HN","HT","JM","KN","KY","LC","MF","MQ","MS","NI","PA","PM","PR","SV","SX","TC","TT","VC","VG","VI"});
            REGIONS.put("guney amerika",new String[]{"Güney Amerika","AR","BO","BR","CL","CO","EC","FK","GF","GY","PE","PY","SR","UY","VE"});
            REGIONS.put("avrupa",("Avrupa AD AL AM AT AX AZ BA BE BG BY CH CY CZ DE DK EE ES FI FO FR GB GE GG GI GR HR HU IE IM IS IT JE KZ LI LT LU LV MC MD ME MK MT NL NO PL PT RO RS RU SE SI SJ SK SM TR UA VA").split(" "));
            REGIONS.put("asya",("Asya AE AF AM AZ BD BH BN BT CN CY GE HK ID IL IN IQ IR JO JP KG KH KP KR KW KZ LA LB LK MM MN MO MV MY NP OM PH PK PS QA RU SA SG SY TH TJ TL TM TR TW UZ VN YE").split(" "));
            REGIONS.put("afrika",("Afrika AO BF BI BJ BW CD CF CG CI CM CV DJ DZ EG EH ER ET GA GH GM GN GQ GW KE KM LR LS LY MA MG ML MR MU MW MZ NA NE NG RE RW SC SD SH SL SN SO SS ST SZ TD TG TN TZ UG YT ZA ZM ZW").split(" "));
            REGIONS.put("okyanusya",("Okyanusya AS AU CK FJ FM GU KI MH MP NC NF NR NU NZ PF PG PN PW SB TK TO TV UM VU WF WS").split(" "));
            REGIONS.put("antarktika",("Antarktika AQ BV GS HM TF").split(" "));
            for(String code:Locale.getISOCountries()){
                Locale locale=new Locale("",code);
                for(String name:new String[]{countryName(code),locale.getDisplayCountry(TR),locale.getDisplayCountry(Locale.ENGLISH)}) {
                    String a=norm(name).trim();if(a.length()>=3)addAlias(a,code);
                }
            }
            String[][] extra={{"deutschland","DE"},{"amerika","US"},{"united states of america","US"},{"usa","US"},{"abd","US"},{"birlesik krallik","GB"},{"uk","GB"},{"ingiltere","GB"},{"turkey","TR"},{"turkiye","TR"},{"czech republic","CZ"}};
            for(String[] a:extra)addAlias(a[0],a[1]);
            Collections.sort(ALIASES,(a,b)->Integer.compare(b.name.length(),a.name.length()));
        }
        private static Set<String> words(String s){return new LinkedHashSet<>(Arrays.asList(s.split(" ")));}
        private static String norm(String s){return Normalizer.normalize(s.toLowerCase(Locale.ROOT).replace('ı','i'),Normalizer.Form.NFD).replaceAll("\\p{M}+","");}
        private static java.util.regex.Pattern pattern(String body){return java.util.regex.Pattern.compile(B+"(?:"+body+")"+E);}
        private static java.util.regex.Pattern regionPattern(String a){return pattern(java.util.regex.Pattern.quote(a)+"(?:daki|deki|nin|nun|in|un)?");}
        private static boolean has(java.util.regex.Pattern p,String s){return p.matcher(s).find();}
        private static String remove(java.util.regex.Pattern p,String s){return p.matcher(s).replaceAll(" ");}
        static String countryName(String c){
            switch(c){case "US":return "ABD";case "GB":return "İngiltere";case "KR":return "Güney Kore";default:return new Locale("",c).getDisplayCountry(TR);}
        }
        private static final class Alias {
            final String name,code; final java.util.regex.Pattern p;
            Alias(String a,String c){name=a;code=c;p=pattern(java.util.regex.Pattern.quote(a)+"(?:nin|nun|in|un)?");}
        }
        private static void addAlias(String a,String c){for(Alias x:ALIASES)if(x.name.equals(a)&&x.code.equals(c))return;ALIASES.add(new Alias(a,c));}
        private static final class Hit {
            final int start,end;final String code;
            Hit(int s,int e,String c){start=s;end=e;code=c;}
        }
        private static Set<String> countries(String command){
            Set<String> out=new LinkedHashSet<>();
            java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\(([A-Za-z]{2})\\)").matcher(command);
            while(m.find()){String cc=m.group(1).toUpperCase(Locale.ROOT);if(CODES.contains(cc))out.add(cc);}
            m=java.util.regex.Pattern.compile("^([A-Z]{2})(?=\\s|:|$)").matcher(command.trim());
            if(m.find()&&CODES.contains(m.group(1))&&!"VE".equals(m.group(1)))out.add(m.group(1));
            String s=norm(command);List<Hit> hits=new ArrayList<>(),accepted=new ArrayList<>();
            for(Alias a:ALIASES){m=a.p.matcher(s);while(m.find())hits.add(new Hit(m.start(),m.end(),a.code));}
            Collections.sort(hits,(a,b)->Integer.compare(b.end-b.start,a.end-a.start));
            for(Hit x:hits){
                boolean covered=false;
                for(Hit y:accepted)if(y.start<=x.start&&y.end>=x.end&&(y.start!=x.start||y.end!=x.end)){covered=true;break;}
                if(!covered){accepted.add(x);out.add(x.code);}
            }
            return out;
        }
        private static List<String> regions(String s){List<String> out=new ArrayList<>();for(String r:REGIONS.keySet())if(has(regionPattern(r),s))out.add(r);return out;}
        private static Set<String> categories(String s){
            Set<String> tokens=new HashSet<>(Arrays.asList(s.split("[^a-z0-9]+")));
            Set<String> result=new LinkedHashSet<>();
            for(Map.Entry<String,String[]> entry:STEMS.entrySet())
                for(String a:entry.getValue())for(String suffix:SUFFIX)if(tokens.contains(a+suffix))result.add(entry.getKey());
            if(has(EDUCATION,s))result.add("eğitim");
            return result;
        }
        private static Set<Integer> quality(String command){
            String s=norm(command);Set<Integer> out=new LinkedHashSet<>();
            for(int i=0;i<QUALITY.length;i++)if(has(QUALITY[i],s)){out.add(HEIGHTS[i]);s=remove(QUALITY[i],s);}
            return out;
        }
        private static boolean blocked(String command){String s=norm(command);return has(BLOCK,s)||has(EXCLUDE,s);}
        private static boolean needsReview(String command){
            String s=norm(command);
            return blocked(command)||has(MARKED,s)||countries(command).size()>1||!regions(s).isEmpty()||!quality(command).isEmpty()||!categories(s).isEmpty()||has(ALL,s);
        }
        static boolean isStoredReview(String command){
            String n=norm(command);
            return has(MARKED,n)||!quality(command).isEmpty();
        }
        final Set<String> countries,groups;final String scope;final Integer minHeight;
        CommonAiCommand(Set<String> c,Set<String> g,String s,Integer h){countries=c;groups=g;scope=s;minHeight=h;}
        // FINAL 158: the chosen M3U menu sets the intent, not individual words.
        // Only action tokens are stripped; parse() still validates all other filters.
        static CommonAiCommand parseM3u158(String command, boolean movies){
            String query=command.replaceAll("(?iu)(?<![\\p{L}\\p{N}])(?:m3u8?|aktar|gonder|gönder)(?![\\p{L}\\p{N}])"," ").trim();
            CommonAiCommand base=parse(query,true);
            if(base.minHeight!=null)throw new IllegalArgumentException("Ölçülmüş çözünürlük için AI • Katalog / kayıt inceleme menüsünü açın.");
            Set<String> allowed=movies?words("film dizi"):words("yerel ulusal haber belgesel spor çocuk");
            if(!base.groups.equals(DIRECTORY)&&!allowed.containsAll(base.groups))
                throw new IllegalArgumentException(movies?"Bu menüde yalnızca sinema ve dizi kategorileri seçilebilir.":"Sinema ve dizi için ayrı AI menüsünü açın; diğer kategoriler için uygun menüyü seçin.");
            Set<String> selected=new LinkedHashSet<>(base.groups);
            selected.retainAll(allowed);
            if(selected.isEmpty())throw new IllegalArgumentException("Seçilen kategoride M3U araması yapılamıyor.");
            return new CommonAiCommand(base.countries,selected,base.scope,null);
        }
        static CommonAiCommand parse(String command){return parse(command,false);}
        static CommonAiCommand parse(String command,boolean directory){
            if(blocked(command))throw new IllegalArgumentException("Bu komut desteklenen kayıt incelemesi kapsamında değil.");
            String rest=norm(command);List<String> regions=regions(rest);
            for(String region:regions)rest=remove(regionPattern(region),rest);
            Set<String> cc=countries(regions.isEmpty()?command:rest);
            boolean bareWorld=norm(command).trim().equals("dunya");
            boolean global=bareWorld||has(GLOBAL,norm(command));
            if((global&&(!regions.isEmpty()||!cc.isEmpty()))||(!regions.isEmpty()&&!cc.isEmpty()))
                throw new IllegalArgumentException("Dünya geneli, kıta veya ülke listesinden yalnızca bir kapsam seçin.");
            if(!global&&regions.isEmpty()&&cc.isEmpty())throw new IllegalArgumentException("Ülke, kıta veya tüm dünya belirtin.");
            Set<String> selected=new LinkedHashSet<>();List<String> labels=new ArrayList<>();
            if(global){selected=null;labels.add("Dünya geneli");}
            else if(!regions.isEmpty())for(String r:regions){String[] a=REGIONS.get(r);labels.add(a[0]);for(int i=1;i<a.length;i++)selected.add(a[i]);}
            else {selected.addAll(cc);for(String c:new TreeSet<>(cc))labels.add(countryName(c));}
            rest=bareWorld?"":remove(GLOBAL,rest);
            for(Alias a:ALIASES)if(cc.contains(a.code))rest=remove(a.p,rest);
            for(String c:cc)rest=remove(pattern(c.toLowerCase(Locale.ROOT)),rest);
            boolean all=has(ALL,rest);rest=remove(ALL,rest);
            Set<String> requested=categories(remove(pattern("tum|butun|hepsi|all"),rest));
            Set<String> supported=directory?DIRECTORY:SAFE;
            if(!supported.containsAll(requested))throw new IllegalArgumentException("Bu kategori seçilen kayıt inceleme kipinde desteklenmiyor.");
            Set<String> groups=all||requested.isEmpty()?new LinkedHashSet<>(supported):requested;
            Set<Integer> quality=quality(command);
            if(quality.size()>1)throw new IllegalArgumentException("Bir minimum görüntü kalitesi belirtin.");
            for(int i:new int[]{1,0,2})rest=remove(QUALITY[i],rest);
            rest=remove(pattern("(?:tekrarlanan|mukerrer)\\s+kayitlari\\s+(?:gosterme|ayikla)"),rest);
            for(String w:rest.split("[^a-z0-9]+"))if(!w.isEmpty()&&!NEUTRAL.contains(w)&&categories(w).isEmpty())
                throw new IllegalArgumentException("Komutta desteklenmeyen ek filtre var. Ülke/kıta, kategori ve isteğe bağlı minimum çözünürlük belirtin.");
            return new CommonAiCommand(selected,groups,join(labels),quality.isEmpty()?null:quality.iterator().next());
        }
        static String join(Collection<String> xs){StringBuilder b=new StringBuilder();for(String s:xs){if(b.length()>0)b.append(", ");b.append(s);}return b.toString();}
    }

    static final class AiDirectoryEntry {
        final String name,country; final Set<String> groups;
        AiDirectoryEntry(String n,String c,Set<String> g){name=n;country=c;groups=g;}
    }
    static final class AiDirectoryResult {
        final List<AiDirectoryEntry> items;
        final Map<String,Integer> categoryCounts=new TreeMap<>();
        final Set<String> countries=new HashSet<>();
        final int sourceSize,excluded,duplicates;
        AiDirectoryResult(List<AiDirectoryEntry> i,int s,int e,int d){
            items=i;sourceSize=s;excluded=e;duplicates=d;
            for(AiDirectoryEntry row:i){countries.add(row.country);for(String g:row.groups)categoryCounts.put(g,categoryCounts.containsKey(g)?categoryCounts.get(g)+1:1);}
        }
    }
    private static final java.util.regex.Pattern DIRECTORY_BLOCKED=java.util.regex.Pattern.compile(
        "(?<![a-z0-9])(?:adult[a-z]*|xxx|porn[a-z]*|nsfw|18plus|18\\+|erotik[a-z]*|yetiskin[a-z]*|casino[a-z]*|gambling[a-z]*|betting[a-z]*|bahis[a-z]*|tobacco|vape|alcohol)(?![a-z0-9])");
    private static String aiDirectoryCategory(String text){
        String s=CommonAiCommand.norm(text.trim());
        switch(s){
            case "local":case "regional":case "yerel":return "yerel";
            case "national":case "ulusal":return "ulusal";
            case "news":case "haber":return "haber";
            case "documentary":case "documentaries":case "belgesel":return "belgesel";
            case "education":case "educational":case "egitim":return "eğitim";
            case "movies":case "movie":case "film":case "sinema":return "film";
            case "series":case "dizi":return "dizi";
            case "kids":case "children":case "cocuk":return "çocuk";
            case "sports":case "sport":case "spor":return "spor";
            case "music":case "muzik":return "müzik";
            case "general":case "genel":return "genel";
            case "entertainment":case "eglence":return "eğlence";
            case "culture":case "kultur":return "kültür";
            case "science":case "bilim":return "bilim";
            default:return null;
        }
    }
    private static AiDirectoryEntry aiDirectoryRow(JSONObject row,CommonAiCommand plan){
        if(row==null||!Boolean.FALSE.equals(row.opt("is_nsfw"))||!row.isNull("closed"))return null;
        if(!(row.opt("name") instanceof String)||!(row.opt("country") instanceof String))return null;
        String name=row.optString("name").trim(),cc=row.optString("country").trim().toUpperCase(Locale.ROOT);
        if(!CommonAiCommand.CODES.contains(cc)||name.isEmpty()||name.length()>160||
            name.matches("(?s).*\\p{Cntrl}.*")||name.contains("://")||name.contains("@")||
            DIRECTORY_BLOCKED.matcher(CommonAiCommand.norm(name)).find())return null;
        JSONArray tags=row.optJSONArray("categories");
        if(tags==null||tags.length()==0||tags.length()>30)return null;
        Set<String> groups=new TreeSet<>();
        // All categories must be recognizable directory categories; unknown or
        // disallowed categories never yield an individual displayed record.
        for(int j=0;j<tags.length();j++){
            Object tag=tags.opt(j);if(!(tag instanceof String))return null;
            String category=aiDirectoryCategory((String)tag);if(category==null)return null;
            groups.add(category);
        }
        if(plan.countries!=null&&!plan.countries.contains(cc))return null;
        if(Collections.disjoint(groups,plan.groups))return null;
        return new AiDirectoryEntry(name,cc,groups);
    }
    static AiDirectoryResult aiDirectorySelect(JSONArray rows,CommonAiCommand plan){
        Map<String,AiDirectoryEntry> unique=new LinkedHashMap<>();int skipped=0,duplicates=0;
        for(int i=0;i<rows.length();i++){
            AiDirectoryEntry row=aiDirectoryRow(rows.optJSONObject(i),plan);
            if(row==null){skipped++;continue;}
            String key=row.country+"|"+CommonAiCommand.norm(row.name).replaceAll("\\s+"," ").trim();
            AiDirectoryEntry prior=unique.get(key);
            if(prior==null)unique.put(key,row);
            else {duplicates++;prior.groups.addAll(row.groups);}
        }
        List<AiDirectoryEntry> entries=new ArrayList<>(unique.values());
        Collections.sort(entries,(a,b)->{int c=a.country.compareTo(b.country);return c==0?a.name.compareToIgnoreCase(b.name):c;});
        return new AiDirectoryResult(entries,rows.length(),skipped,duplicates);
    }
}

