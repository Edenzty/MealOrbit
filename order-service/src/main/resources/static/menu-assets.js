"use strict";
// Original generated demo imagery, paired by stable product identifiers.
const MENU_ASSETS=Object.freeze({
 "DISH:N01":{file:"tomato-beef-rice.png",description:"浓郁番茄炖牛肉，配一碗软糯米饭。",tag:"浓郁番茄"},
 "DISH:N02":{file:"mushroom-chicken-rice.png",description:"菌菇的鲜，遇上嫩滑鸡肉。",tag:"菌香满满"},
 "DISH:N03":{file:"lemon-black-tea.png",description:"清爽柠檬与醇香红茶，刚好解腻。",tag:"清爽配餐"},
 "DISH:N04":{file:"crispy-chicken-bites.png",description:"金黄酥脆的小食，再给这一餐加点快乐。",tag:"酥脆小食"},
 "DISH:N05":{file:"black-pepper-chicken-rice.png",description:"黑椒酱汁搭配鸡腿肉与时蔬。",tag:"黑椒风味"},
 "DISH:S01":{file:"signature-braised-rice.png",description:"一碗热乎的招牌饭，认真对待每一餐。",tag:"门店招牌"},
 "DISH:S02":{file:"lemon-black-tea.png",description:"清爽茶香，为好胃口收个尾。",tag:"清爽配餐"},
 "DISH:N-SBX-001":{file:"sandbox-voucher.svg",description:"仅用于支付宝沙箱支付验收，不提供实物。",tag:"沙箱测试"},
 "BUNDLE:B01":{file:"beef-tea-combo.png",description:"番茄牛肉饭 + 柠檬红茶，饭与茶都刚刚好。",tag:"饭 + 饮品"},
 "BUNDLE:B02":{file:"chicken-bites-combo.png",description:"菌菇鸡肉饭 + 香酥鸡块，一餐双重满足。",tag:"饭 + 小食"}
});
function menuAsset(kind,reference){return MENU_ASSETS[kind+":"+reference]||{file:"menu-fallback.svg",description:"门店现售商品，具体说明请查看商品信息。",tag:kind==="BUNDLE"?"组合套餐":"门店单品"};}
function productImage(kind,reference,name,cls=""){
 const img=document.createElement("img");img.className="product-image "+cls;img.src="/assets/food/"+menuAsset(kind,reference).file;
 img.alt=name+" · 菜品示意图";img.loading="lazy";img.decoding="async";img.width=640;img.height=640;
 img.addEventListener("error",()=>{img.src="/assets/food/menu-fallback.svg";},{once:true});return img;
}
function productCell(kind,reference,name,subtitle=""){
 const cell=document.createElement("div");cell.className="product-cell";cell.append(productImage(kind,reference,name));
 const text=document.createElement("div"),title=document.createElement("strong");title.textContent=name;text.append(title);
 if(subtitle){const detail=document.createElement("small");detail.textContent=subtitle;text.append(detail);}cell.append(text);return cell;
}
