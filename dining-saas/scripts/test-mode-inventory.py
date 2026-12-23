#!/usr/bin/env python3
"""Inventory original JUnit declaration/parameter sources and inherited execution suites."""
import argparse, hashlib, json, pathlib, re, textwrap

def mask(source):
    # Retain offsets/newlines, erase strings/comments so braces in SQL and JSON cannot affect class scope.
    pattern=r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/'
    return re.sub(pattern,lambda m:''.join('\n' if c=='\n' else ' ' for c in m[0]),source)

def inventory(root):
    classes={}
    for file in sorted(root.rglob('*.java')):
        source=file.read_text(); clean=mask(source); depth=[0]*(len(clean)+1)
        for i,c in enumerate(clean): depth[i+1]=depth[i]+(c=='{')-(c=='}')
        package=re.search(r'package\s+([\w.]+);',clean)[1]
        # Only package/import declarations and prior top-level class boundaries
        # terminate the annotation prefix. A properties={...} brace is not one.
        boundary=max((m.end() for m in re.finditer(r'\b(?:package|import)\s+[^;]+;',clean)),default=0)
        for found in re.finditer(r'\bclass\s+(\w+)(?:\s+extends\s+([\w.]+))?[^\{]*\{',clean):
            if depth[found.start()]!=0: continue
            start=found.end()-1; end=start+1
            while end<len(clean) and depth[end]!=0: end+=1
            before=source[boundary:found.start()]
            boundary=end
            methods=[]
            for test in re.finditer(r'@(?:[\w]+\.)*(Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\b',clean[start:end]):
                at=start+test.start()
                if depth[at]!=1: continue
                declaration=re.search(r'\b(?:void|Stream<[^>]+>|Collection<[^>]+>)\s+(\w+)\s*\(',clean[at:end])
                if not declaration: continue
                opening=clean.find('{',at+declaration.end(),end)
                closing=opening+1
                while closing<end and depth[closing]!=1: closing+=1
                body=textwrap.dedent(source[opening:closing]).strip()
                methods.append({'name':declaration[1],'kind':test[1],'line':source.count('\n',0,at)+1,'annotationsAndSignature':source[at:opening].strip(),'bodySha256':hashlib.sha256(body.encode()).hexdigest()})
            name=found[1]
            classes[name]={'class':name,'package':package,'file':str(file.relative_to(root)),'parent':found[2], 'abstract':bool(re.search(r'\babstract\s*$',mask(before))), 'classAnnotations':before.strip(), 'methods':methods}
    def effective(name,seen=()):
        if name in seen or name not in classes: return {}
        item=classes[name]; result=effective(item['parent'],seen+(name,)) if item['parent'] else {}
        result.update({method['name']:{**method,'declaredIn':name} for method in item['methods']})
        return result
    def contexts(name,seen=()):
        if name in seen or name not in classes:return []
        item=classes[name]
        return (contexts(item['parent'],seen+(name,)) if item['parent'] else [])+[{'declaredIn':name,'annotations':item['classAnnotations']}]
    for name,item in classes.items():
        item['effectiveTests']=list(effective(name).values())
        item['contextChain']=contexts(name)
    return {'classes':list(classes.values()),'inheritsTest':[{'class':name,'parent':c['parent']} for name,c in classes.items() if c['parent'] and c['parent'].endswith('Test')]}

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--source-root',type=pathlib.Path,required=True);p.add_argument('--output',type=pathlib.Path,required=True);a=p.parse_args()
    data=inventory(a.source_root);a.output.parent.mkdir(parents=True,exist_ok=True);a.output.write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps({'classes':len(data['classes']),'inheritsTest':len(data['inheritsTest']),'declarations':sum(len(c['methods']) for c in data['classes'])}))
