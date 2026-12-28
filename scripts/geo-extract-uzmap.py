import json,re,sys
src=open(sys.argv[1],encoding='utf-8').read()
def block(name):
    i=src.index('var %s = '%name)+len('var %s = '%name)
    j=src.index('\n};',i)+2
    return json.loads(src[i:j])
out={'regions':block('regionShapes'),'districts':block('districtShapes'),
     'country':re.search(r'var COUNTRY_PATH = "([^"]+)"',src).group(1)}
json.dump(out,open(sys.argv[2],'w'))
print(len(out['regions']),sum(len(v) for v in out['districts'].values()))
