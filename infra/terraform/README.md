# Infrastructure (Terraform)

Provisions what the services need on AWS:

- **VPC** across 3 AZs: private subnets for nodes, public subnets for load balancers, tagged for the AWS Load Balancer Controller
- **EKS** cluster with an autoscaling managed node group
- **ECR** repositories per service: immutable tags, scan-on-push, keep the last 20 images

```bash
terraform init
terraform plan -out plan.tfplan
terraform apply plan.tfplan
$(terraform output -raw configure_kubectl)
kubectl apply -k ../../k8s/overlays/prod
```

> **Cost warning:** EKS, NAT gateways and EC2 nodes are billed by the hour. Run `terraform destroy` when you're done.

CI runs `terraform fmt -check` and `terraform validate` on every push. It doesn't run `apply`, so no cloud account is needed to check the code.
